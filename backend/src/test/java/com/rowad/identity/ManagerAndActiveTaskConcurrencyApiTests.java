package com.rowad.identity;

import com.rowad.orders.*;
import com.rowad.payments.PaymentService;
import com.rowad.shared.api.*;
import com.rowad.tasks.*;
import com.rowad.tasks.files.*;
import com.rowad.testing.DisposableDatabaseGuard;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;
import javax.net.ssl.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.*;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Real HTTPS with lock-observed PostgreSQL transactions. Known F03 regressions
 * remain red; no new audit dispatcher, manager limit or application migration. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named="ROWAD_ADMIN_RACE_RUN_ID",matches="[a-f0-9]{32}")
class ManagerAndActiveTaskConcurrencyApiTests {
    private static final String TLS_PASSWORD="Manager-TLS-Test-2026!";
    private static Path root,keyStore;
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordService passwords;
    @Autowired ObjectMapper json;
    @Autowired OrderService orders;
    @Autowired OrderQueryService orderQueries;
    @Autowired PaymentService payments;
    @Autowired TaskDraftService drafts;
    @Autowired TemporaryUploadService uploads;
    private UUID managerRole,employeeRole,technicianRole,a,b,technician,customRole;
    private String prefix,password;
    private List<String> originalGrants;
    private long originalRoleVersion;
    private String originalName,originalDescription;
    private final List<UUID> fixtureUsers=new ArrayList<>();
    private final List<UUID> tasks=new ArrayList<>();
    private final List<Map<String,Object>> requests=new ArrayList<>();
    private static final List<String> TASK_GRANTS=List.of("tasks.read.all","tasks.start","tasks.complete.assigned","tasks.fail.assigned");

    @DynamicPropertySource static void destination(DynamicPropertyRegistry properties)throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();root=Path.of(System.getenv("ROWAD_ADMIN_RACE_ROOT")).toRealPath();
        assertEquals(Path.of("C:/RowadBuildCache/disposable/admin-task-races").toRealPath(),root.getParent());
        assertEquals(root.resolve("cluster"),Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath());
        assertEquals(System.getenv("ROWAD_ADMIN_RACE_RUN_ID"),Files.readString(root.resolve("ROWAD_ADMIN_RACE.marker")).trim());
        keyStore=root.resolve("loopback.p12").toRealPath();
        properties.add("server.ssl.enabled",()->true);properties.add("server.ssl.key-store",()->keyStore.toUri().toString());
        properties.add("server.ssl.key-store-type",()->"PKCS12");properties.add("server.ssl.key-store-password",()->TLS_PASSWORD);
        properties.add("spring.datasource.hikari.maximum-pool-size",()->8);
        properties.add("ROWAD_RENDERER_JAR",()->"");
        properties.add("rowad.backup.command-root",()->"");properties.add("rowad.backup.command-status-manifest",()->"");
    }
    @BeforeEach void prepare() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();assertEquals(0,activeManagers());
        managerRole=role("SYSTEM_MANAGER");employeeRole=role("EMPLOYEE");technicianRole=role("TECHNICIAN");
        originalGrants=grants();originalRoleVersion=roleVersion(managerRole);
        originalName=jdbc.queryForObject("SELECT name_ar FROM app_role WHERE id=?",String.class,managerRole);
        originalDescription=jdbc.queryForObject("SELECT description_ar FROM app_role WHERE id=?",String.class,managerRole);
        prefix="admin21_"+UUID.randomUUID().toString().replace("-","")+"_";password="Aa1!"+UUID.randomUUID();
        a=user("a",managerRole);b=user("b",managerRole);
        customRole=UUID.randomUUID();jdbc.update("INSERT INTO app_role(id,code,name_ar,description_ar,protected) VALUES (?,?,'فني معزول','فني معزول',false)",customRole,"TASK_"+UUID.randomUUID().toString().replace("-","").toUpperCase());
        for(String key:TASK_GRANTS)jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) VALUES (?,?,?)",UUID.randomUUID(),customRole,key);
        technician=user("technician",customRole);assertEquals(2,activeManagers());assertEquals(2,loginEligibleManagers());
    }
    @AfterEach void retireOwnedFixtureIdentities() {
        SecurityContextHolder.clearContext();DisposableDatabaseGuard.verifyEnvironmentAndServer();
        // Preserve referenced synthetic business rows; only this case's identities
        // are retired by test SQL so the next case starts with no active managers.
        for(UUID id:fixtureUsers)jdbc.update("UPDATE app_user SET active=false WHERE id=?",id);
        if(originalGrants!=null){jdbc.update("DELETE FROM role_permission WHERE role_id=?",managerRole);for(String key:originalGrants)jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) VALUES (?,?,?)",UUID.randomUUID(),managerRole,key);jdbc.update("UPDATE app_role SET version=?,name_ar=?,description_ar=? WHERE id=?",originalRoleVersion,originalName,originalDescription,managerRole);}
    }
    static Stream<Arguments> administrativeRaces(){return Stream.of("deactivate-deactivate","unassign-deactivate","core-users-deactivate","core-roles-deactivate","noncore-grant-deactivate","protected-role-delete-deactivate","three-way-removal-role-delete","custom-role-delete-unassign").flatMap(kind->IntStream.rangeClosed(1,3).mapToObj(repetition->Arguments.of(kind,repetition)));}
    @ParameterizedTest @MethodSource("administrativeRaces")
    void concurrentAdministrativeChangesKeepRecoverableManagers(String kind,int repetition)throws Exception {
        List<Submitted> commands=new ArrayList<>();
        HttpClient first=login("a"),second=login("a");
        switch(kind){
            case "deactivate-deactivate"->{commands.add(sub(first,"PATCH","/api/v1/admin/users/"+a,Map.of("active",false),userVersion(a)));commands.add(sub(second,"PATCH","/api/v1/admin/users/"+b,Map.of("active",false),userVersion(b)));}
            case "unassign-deactivate"->{commands.add(sub(first,"PATCH","/api/v1/admin/users/"+a,Map.of("roleIds",List.of(employeeRole)),userVersion(a)));commands.add(sub(second,"PATCH","/api/v1/admin/users/"+b,Map.of("active",false),userVersion(b)));}
            case "core-users-deactivate","core-roles-deactivate","noncore-grant-deactivate"->{String removed=kind.equals("core-users-deactivate")?"users.manage":kind.equals("core-roles-deactivate")?"roles.manage":"catalog.manage";commands.add(sub(first,"PUT","/api/v1/admin/roles/"+managerRole,roleBody(originalGrants.stream().filter(g->!g.equals(removed)).toList()),roleVersion(managerRole)));commands.add(sub(second,"PATCH","/api/v1/admin/users/"+a,Map.of("active",false),userVersion(a)));}
            case "protected-role-delete-deactivate"->{commands.add(sub(first,"DELETE","/api/v1/admin/roles/"+managerRole,Map.of(),roleVersion(managerRole)));commands.add(sub(second,"PATCH","/api/v1/admin/users/"+a,Map.of("active",false),userVersion(a)));}
            case "three-way-removal-role-delete"->{commands.add(sub(first,"PATCH","/api/v1/admin/users/"+a,Map.of("active",false),userVersion(a)));commands.add(sub(second,"PATCH","/api/v1/admin/users/"+b,Map.of("roleIds",List.of(employeeRole)),userVersion(b)));commands.add(sub(login("a"),"DELETE","/api/v1/admin/roles/"+managerRole,Map.of(),roleVersion(managerRole)));}
            case "custom-role-delete-unassign"->{commands.add(sub(first,"DELETE","/api/v1/admin/roles/"+customRole,Map.of(),roleVersion(customRole)));commands.add(sub(second,"PATCH","/api/v1/admin/users/"+technician,Map.of("roleIds",List.of(employeeRole)),userVersion(technician)));}
            default->throw new IllegalArgumentException(kind);
        }
        RaceResult raced=managerLockRace(commands);
        var responses=raced.responses();
        assertTrue(responses.stream().allMatch(r->Set.of(200,204,401,409).contains(r.statusCode())),responses.toString());
        for(var response:responses)if(response.statusCode()==409)assertTrue(Set.of("LAST_MANAGER_REQUIRED","PROTECTED_ROLE","ROLE_ASSIGNED").contains(object(response.body()).get("code")),statusText(response));
        if(Set.of("deactivate-deactivate","unassign-deactivate","core-users-deactivate","core-roles-deactivate","protected-role-delete-deactivate","three-way-removal-role-delete").contains(kind)){
            assertEquals(1,responses.stream().filter(r->r.statusCode()==200).count());assertEquals(1,activeManagers());
        }else if(kind.equals("noncore-grant-deactivate")){
            assertTrue(responses.stream().anyMatch(r->r.statusCode()==200));assertTrue(activeManagers()>=1);
        }else{
            assertStatus(responses.get(1),200);assertTrue(Set.of(204,409).contains(responses.get(0).statusCode()));
            assertEquals(2,activeManagers());assertEquals(responses.get(0).statusCode()==204?0:1,jdbc.queryForObject("SELECT count(*) FROM app_role WHERE id=?",Integer.class,customRole));
        }
        assertProtectedCore();assertEquals(activeManagers(),loginEligibleManagers());
        List<String> recovered=verifyEverySurvivingManagerAccess();
        evidence("race-"+kind+"-"+repetition,Map.of("kind",kind,"repetition",repetition,"blockerPid",raced.blockerPid(),"blockedRuntimeConnections",raced.waiters(),"statuses",responses.stream().map(HttpResponse::statusCode).toList(),"survivingActiveManagers",activeManagers(),"loginEligibleManagers",loginEligibleManagers(),"freshManagerLoginAndAdminStatuses",recovered,"protectedRoleAndCoreGrantsRetained",true,"genericAuditDispatchRequired",false),"PASS");
    }
    private record Submitted(HttpClient client,HttpRequest request) {}
    private record RaceResult(int blockerPid,List<Map<String,Object>> waiters,List<HttpResponse<byte[]>> responses) {}
    private Submitted sub(HttpClient client,String method,String path,Map<String,?> body,Long version)throws Exception{return new Submitted(client,request(client,method,path,body,version));}
    private RaceResult managerLockRace(List<Submitted> commands)throws Exception {
        try(Connection blocker=observer();Connection monitor=observer();var pool=Executors.newFixedThreadPool(commands.size())){
            blocker.setAutoCommit(false);int pid=pid(blocker);
            try(var sql=blocker.prepareStatement("SELECT id FROM app_role WHERE id=? FOR UPDATE")){sql.setObject(1,managerRole);try(var row=sql.executeQuery()){assertTrue(row.next());}}
            var futures=commands.stream().map(command->pool.submit(()->command.client().send(command.request(),HttpResponse.BodyHandlers.ofByteArray()))).toList();
            List<Map<String,Object>> waiters;
            try{waiters=awaitWaiters(monitor,commands.size(),"position('SYSTEM_MANAGER' in query)>0 AND position('FOR UPDATE' in query)>0",pid);}
            finally{blocker.commit();}
            List<HttpResponse<byte[]>> responses=new ArrayList<>();
            for(int i=0;i<futures.size();i++){var response=futures.get(i).get(40,TimeUnit.SECONDS);responses.add(response);record(commands.get(i).request().method(),commands.get(i).request().uri().getPath(),response);}
            return new RaceResult(pid,waiters,responses);
        }
    }
    private List<Map<String,Object>> awaitWaiters(Connection monitor,int count,String filter,int blocker)throws Exception {
        List<Map<String,Object>> waiters=new ArrayList<>();long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
        do{waiters.clear();try(var sql=monitor.createStatement();var rows=sql.executeQuery("SELECT pid,wait_event,pg_blocking_pids(pid)::text FROM pg_stat_activity WHERE datname=current_database() AND usename='rowad_runtime' AND state='active' AND wait_event_type='Lock' AND "+filter)){while(rows.next())waiters.add(Map.of("pid",rows.getInt(1),"waitEvent",rows.getString(2),"blockingPids",rows.getString(3)));}if(waiters.size()==count)break;Thread.sleep(75);}while(System.nanoTime()<deadline);
        assertEquals(count,waiters.size(),"All distinct HTTP commands must be visibly blocked in PostgreSQL before release");
        assertEquals(count,waiters.stream().map(w->w.get("pid")).distinct().count());
        assertTrue(waiters.stream().allMatch(w->!w.get("blockingPids").equals("{}")));
        assertTrue(waiters.stream().anyMatch(w->w.get("blockingPids").toString().contains(Integer.toString(blocker))));return List.copyOf(waiters);
    }

    @RepeatedTest(3) void simultaneousActiveTaskAdministrativeChangesAreRejected()throws Exception {
        createTasks(true);String before=fingerprint();
        List<Submitted> commands=List.of(sub(login("a"),"PATCH","/api/v1/admin/users/"+technician,Map.of("active",false),userVersion(technician)),sub(login("a"),"PATCH","/api/v1/admin/users/"+technician,Map.of("roleIds",List.of(employeeRole)),userVersion(technician)),sub(login("a"),"PUT","/api/v1/admin/roles/"+customRole,taskRoleBody(List.of("tasks.read.all","tasks.start")),roleVersion(customRole)),sub(login("a"),"DELETE","/api/v1/admin/roles/"+customRole,Map.of(),roleVersion(customRole)));
        RaceResult raced=managerLockRace(commands);
        for(int i=0;i<4;i++){assertStatus(raced.responses().get(i),409);String code=i==3?"ROLE_ASSIGNED":"ASSIGNED_TASKS_IN_PROGRESS";assertEquals(code,object(raced.responses().get(i).body()).get("code"));if(i<3)assertTaskNumbers(raced.responses().get(i));}
        assertEquals(before,fingerprint());assertTasks("IN_PROGRESS","IN_PROGRESS");verifyEverySurvivingManagerAccess();
        evidence("active-task-administration-race-"+UUID.randomUUID(),Map.of("blockerPid",raced.blockerPid(),"blockedRuntimeConnections",raced.waiters(),"statuses",List.of(409,409,409,409),"activeTaskCount",2,"rowsUnchanged",true,"claimIdentityRetained",true,"freshTechnicianTaskReadStatus",readTask(login("technician"),tasks.getFirst()),"survivingManagerLoginAndAdminStatus",200),"PASS");
    }

    @Test void routineActiveTaskGuardsAndPermittedCredentialRecoveryPreserveOutcomes()throws Exception {
        createTasks(true);HttpClient admin=login("a"),oldTech=login("technician");String before=fingerprint();
        for(var response:List.of(send(admin,"PATCH","/api/v1/admin/users/"+technician,Map.of("active",false),userVersion(technician)),send(admin,"DELETE","/api/v1/admin/users/"+technician,Map.of(),userVersion(technician)),send(admin,"PATCH","/api/v1/admin/users/"+technician,Map.of("roleIds",List.of(employeeRole)),userVersion(technician)),send(admin,"PUT","/api/v1/admin/roles/"+customRole,taskRoleBody(TASK_GRANTS.stream().filter(k->!k.equals("tasks.complete.assigned")).toList()),roleVersion(customRole)),send(admin,"PUT","/api/v1/admin/roles/"+customRole,taskRoleBody(TASK_GRANTS.stream().filter(k->!k.equals("tasks.fail.assigned")).toList()),roleVersion(customRole)))){assertError(response,409,"ASSIGNED_TASKS_IN_PROGRESS");assertTaskNumbers(response);}
        assertEquals(before,fingerprint());assertTasks("IN_PROGRESS","IN_PROGRESS");
        // Reset is an implemented permitted operation, not an invented task guard.
        var reset=send(admin,"POST","/api/v1/admin/users/"+technician+"/reset-password",Map.of(),null);assertStatus(reset,200);String temporary=object(reset.body()).get("temporaryPassword").toString();
        assertStatus(get(oldTech,"/api/v1/auth/me"),401);assertTasks("IN_PROGRESS","IN_PROGRESS");
        HttpClient initial=login("technician",temporary);assertStatus(send(initial,"POST","/api/v1/tasks/"+tasks.getFirst()+"/complete",null,null),403);
        String changed="Bb2!"+UUID.randomUUID();assertStatus(send(initial,"POST","/api/v1/auth/change-password",Map.of("currentPassword",temporary,"newPassword",changed),null),204);
        HttpClient recovered=login("technician",changed);assertStatus(send(recovered,"POST","/api/v1/tasks/"+tasks.getFirst()+"/complete",null,null),200);assertStatus(send(recovered,"POST","/api/v1/tasks/"+tasks.getLast()+"/fail",Map.of("failureReason","سبب محفوظ"),null),200);
        assertTasks("COMPLETED","FAILED");String outcomes=taskFingerprint();
        assertStatus(send(admin,"PATCH","/api/v1/admin/users/"+technician,Map.of("roleIds",List.of(employeeRole)),userVersion(technician)),200);assertStatus(get(recovered,"/api/v1/auth/me"),401);
        assertStatus(send(admin,"PATCH","/api/v1/admin/users/"+technician,Map.of("active",false),userVersion(technician)),200);
        assertEquals(outcomes,taskFingerprint());verifyEverySurvivingManagerAccess();
        evidence("active-task-guards-credential-recovery-terminal-changes",Map.of("routineRejections",5,"taskNumbersInDenials",true,"deniedRowsUnchanged",true,"resetDuringTaskPermitted",true,"oldSessionRevoked",true,"firstUseCompletionStatus",403,"passwordChangeStatus",204,"recoveredCompleteAndFailStatuses",List.of(200,200),"postTerminalUnassignmentAndDeactivationStatuses",List.of(200,200),"terminalProvenanceUnchanged",true),"PASS");
    }

    @Test void equivalentExecutionGrantsAndLegitimateManagerChangesKeepFreshAccess()throws Exception {
        createTasks(true);HttpClient admin=login("a"),oldTech=login("technician");
        // Equivalent execution grants across remaining roles preserve task access.
        assertStatus(send(admin,"PATCH","/api/v1/admin/users/"+technician,Map.of("roleIds",List.of(customRole,technicianRole)),userVersion(technician)),200);assertStatus(get(oldTech,"/api/v1/auth/me"),401);
        HttpClient combined=login("technician");assertStatus(send(admin,"PUT","/api/v1/admin/roles/"+customRole,taskRoleBody(List.of("tasks.read.all")),roleVersion(customRole)),200);assertStatus(get(combined,"/api/v1/auth/me"),401);assertTasks("IN_PROGRESS","IN_PROGRESS");
        assertStatus(send(admin,"PATCH","/api/v1/admin/users/"+technician,Map.of("roleIds",List.of(technicianRole)),userVersion(technician)),200);
        assertStatus(send(admin,"DELETE","/api/v1/admin/roles/"+customRole,Map.of(),roleVersion(customRole)),204);
        HttpClient preserved=login("technician");assertStatus(send(preserved,"POST","/api/v1/tasks/"+tasks.getFirst()+"/complete",null,null),200);assertStatus(send(preserved,"POST","/api/v1/tasks/"+tasks.getLast()+"/fail",Map.of("failureReason","منتهي بعد تعديل مشروع"),null),200);assertTasks("COMPLETED","FAILED");
        HttpClient oldB=login("b");var reset=send(admin,"POST","/api/v1/admin/users/"+b+"/reset-password",Map.of(),null);assertStatus(reset,200);assertStatus(get(oldB,"/api/v1/auth/me"),401);String temporary=object(reset.body()).get("temporaryPassword").toString();
        var initial=login("b",temporary);assertStatus(get(initial,"/api/v1/admin/users"),403);String recoveredPassword="Cc3!"+UUID.randomUUID();assertStatus(send(initial,"POST","/api/v1/auth/change-password",Map.of("currentPassword",temporary,"newPassword",recoveredPassword),null),204);usable(login("b",recoveredPassword));
        var reduced=originalGrants.stream().filter(g->!g.equals("catalog.manage")).toList();assertStatus(send(admin,"PUT","/api/v1/admin/roles/"+managerRole,roleBody(reduced),roleVersion(managerRole)),200);assertStatus(get(admin,"/api/v1/auth/me"),401);
        var freshA=login("a");var freshB=login("b",recoveredPassword);usable(freshA);usable(freshB);
        assertStatus(send(freshA,"PATCH","/api/v1/admin/users/"+a,Map.of("roleIds",List.of(employeeRole)),userVersion(a)),200);assertStatus(get(freshA,"/api/v1/auth/me"),401);usable(login("b",recoveredPassword));
        assertError(send(freshB,"PATCH","/api/v1/admin/users/"+b,Map.of("active",false),userVersion(b)),409,"LAST_MANAGER_REQUIRED");assertError(send(freshB,"DELETE","/api/v1/admin/roles/"+managerRole,Map.of(),roleVersion(managerRole)),409,"PROTECTED_ROLE");
        assertEquals(1,activeManagers());assertEquals(1,loginEligibleManagers());assertProtectedCore();
        evidence("equivalent-task-grants-and-legitimate-manager-recovery",Map.ofEntries(Map.entry("unionExecutionGrantsPermitted",true),Map.entry("roleGrantAndAssignmentSessionRevocations",true),Map.entry("unassignedCustomRoleDeletionStatus",204),Map.entry("bothTaskOutcomesPreserved",true),Map.entry("secondManagerResetFirstUseRecovery",true),Map.entry("nonCoreGrantEditFreshAdminAccess",true),Map.entry("legitimateManagerUnassignmentStatus",200),Map.entry("soleManagerDeactivationStatus",409),Map.entry("protectedRoleDeletionStatus",409),Map.entry("freshSurvivingManagerLoginAndAdminStatus",200),Map.entry("survivingLoginEligibleManagers",1)),"PASS");
    }

    @ParameterizedTest @ValueSource(strings={"deactivate","unassign","delete"})
    void expiredOtherManagerCannotPermitConcurrentLossOfOnlyLoginUsableManager(String command)throws Exception {
        HttpClient admin=login("a");var reset=send(admin,"POST","/api/v1/admin/users/"+b+"/reset-password",Map.of(),null);assertStatus(reset,200);
        String temporary=object(reset.body()).get("temporaryPassword").toString();jdbc.update("UPDATE app_user SET temporary_credential_expires_at=clock_timestamp()-interval '1 second' WHERE id=?",b);
        assertStatus(loginResponse(client(),"b",temporary),401);assertEquals(1,loginEligibleManagers());
        var removal=sub(admin,command.equals("delete")?"DELETE":"PATCH","/api/v1/admin/users/"+a,command.equals("delete")?Map.of():command.equals("deactivate")?Map.of("active",false):Map.of("roleIds",List.of(employeeRole)),userVersion(a));
        var deletion=sub(login("a"),"DELETE","/api/v1/admin/roles/"+managerRole,Map.of(),roleVersion(managerRole));
        RaceResult raced=managerLockRace(List.of(removal,deletion));var removed=raced.responses().getFirst();
        assertProtectedCore();int after=loginEligibleManagers();String state=removed.statusCode()==409&&after>=1?"PASS":"FAIL";
        evidence("expiry-gap-concurrent-"+command,Map.ofEntries(Map.entry("command",command),Map.entry("blockerPid",raced.blockerPid()),Map.entry("blockedRuntimeConnections",raced.waiters()),Map.entry("expectedRemovalStatus",409),Map.entry("actualRemovalStatus",removed.statusCode()),Map.entry("protectedRoleDeleteStatus",raced.responses().getLast().statusCode()),Map.entry("expiredManagerLoginStatus",401),Map.entry("activeManagerAssignmentsAfter",activeManagers()),Map.entry("loginEligibleManagersAfter",after),Map.entry("protectedRoleAndCoreGrantsRetained",true),Map.entry("observedDefect","F03")),state);
        assertError(removed,409,"LAST_MANAGER_REQUIRED");assertTrue(after>=1,"The remaining expired active assignment cannot log in");
    }

    @ParameterizedTest @ValueSource(strings={"deactivate","grant-removal"})
    void admittedTaskClaimSerializesWithAdministrativeLossOfExecutionAccess(String kind)throws Exception {
        createTasks(false);HttpClient tech=login("technician"),admin=login("a");UUID task=tasks.getFirst();
        Submitted start=sub(tech,"POST","/api/v1/tasks/"+task+"/start",null,null);
        Submitted change=kind.equals("deactivate")?sub(admin,"PATCH","/api/v1/admin/users/"+technician,Map.of("active",false),userVersion(technician)):sub(admin,"PUT","/api/v1/admin/roles/"+customRole,taskRoleBody(List.of("tasks.read.all","tasks.start")),roleVersion(customRole));
        try(Connection blocker=observer();Connection monitor=observer();var pool=Executors.newFixedThreadPool(2)){
            blocker.setAutoCommit(false);int pid=pid(blocker);try(var sql=blocker.prepareStatement("SELECT id FROM production_task WHERE id=? FOR UPDATE")){sql.setObject(1,task);try(var row=sql.executeQuery()){assertTrue(row.next());}}
            var started=pool.submit(()->start.client().send(start.request(),HttpResponse.BodyHandlers.ofByteArray()));
            List<Map<String,Object>> taskWaiters,adminWaiters;Future<HttpResponse<byte[]>> edited=null;
            try{
                taskWaiters=awaitWaiters(monitor,1,"position('UPDATE production_task SET status' in query)>0",pid);
                edited=pool.submit(()->change.client().send(change.request(),HttpResponse.BodyHandlers.ofByteArray()));
                int startPid=((Number)taskWaiters.getFirst().get("pid")).intValue();
                adminWaiters=awaitWaiters(monitor,1,"position('FROM app_user WHERE id' in query)>0 AND position('FOR UPDATE' in query)>0",startPid);
            }finally{blocker.commit();}
            var sr=started.get(40,TimeUnit.SECONDS);var ar=edited.get(40,TimeUnit.SECONDS);record("POST",start.request().uri().getPath(),sr);record(change.request().method(),change.request().uri().getPath(),ar);
            assertStatus(sr,200);assertError(ar,409,"ASSIGNED_TASKS_IN_PROGRESS");assertEquals(technician,jdbc.queryForObject("SELECT assigned_technician_id FROM production_task WHERE id=?",UUID.class,task));assertTrue(jdbc.queryForObject("SELECT active FROM app_user WHERE id=?",Boolean.class,technician));
            assertStatus(send(login("technician"),"POST","/api/v1/tasks/"+task+"/complete",null,null),200);verifyEverySurvivingManagerAccess();
            evidence("task-claim-administration-"+kind,Map.of("taskBlockerPid",pid,"taskClaimWaiters",taskWaiters,"administrationWaiters",adminWaiters,"taskStartStatus",200,"administrativeStatus",409,"administrativeCode","ASSIGNED_TASKS_IN_PROGRESS","freshTechnicianCompletionStatus",200,"claimIdentityRetained",true,"managerAccessRetained",true),"PASS");
        }
    }

    private void createTasks(boolean start)throws Exception {
        UUID creator=user("creator",employeeRole),cashier=user("cashier",role("CASHIER")),item=UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES (?,'صنف تحقق تزامن',?,'PRODUCT','قطعة',115.00,true)",item,UUID.fromString("00000000-0000-4000-8000-000000000001"));
        actor(creator);UUID order=orders.create(new OrderCreateRequestDto("عميل معزول","0512345678",null,null,"MANUAL",0,List.of(new OrderItemRequestDto(item,0L,new QuantityAmount(new BigDecimal("1.000")),null,money("57.50")),new OrderItemRequestDto(item,0L,new QuantityAmount(new BigDecimal("1.000")),null,money("57.50")))),UUID.randomUUID().toString()).resourceId();
        actor(cashier);payments.confirm(order,money("115.00"),UUID.randomUUID().toString());actor(creator);
        for(var line:orderQueries.detail(order).lines()){UUID upload=uploads.stage(new MockMultipartFile("file","design.pdf","application/pdf",("%PDF-1.7\n"+UUID.randomUUID()+"\n%%EOF\n").getBytes(java.nio.charset.StandardCharsets.UTF_8))).uploadId();tasks.add(drafts.create(new TaskDraftService.Draft("مهمة تحقق تزامن","تفاصيل","شروط",List.of(),List.of(new TaskAttachmentService.Selection(upload,null,AttachmentKind.DESIGN,1,line.id())),order,List.of(line.id()),24),UUID.randomUUID().toString()).resourceId());}
        SecurityContextHolder.clearContext();if(start){HttpClient tech=login("technician");for(UUID task:tasks)assertStatus(send(tech,"POST","/api/v1/tasks/"+task+"/start",null,null),200);assertTasks("IN_PROGRESS","IN_PROGRESS");}
    }
    private void assertTasks(String first,String second){for(int i=0;i<tasks.size();i++){assertEquals(i==0?first:second,jdbc.queryForObject("SELECT status FROM production_task WHERE id=?",String.class,tasks.get(i)));assertEquals(technician,jdbc.queryForObject("SELECT assigned_technician_id FROM production_task WHERE id=?",UUID.class,tasks.get(i)));}}
    private void assertTaskNumbers(HttpResponse<byte[]> response){String message=object(response.body()).get("message").toString();for(UUID task:tasks)assertTrue(message.contains(jdbc.queryForObject("SELECT display_number FROM production_task WHERE id=?",String.class,task)));}
    private String fingerprint(){String pairs=List.of("app_user","app_role","user_role","role_permission","production_task","task_order_line","task_order_line_claim","task_attachment","file_object","idempotency_record").stream().map(t->"'"+t+"',(SELECT coalesce(jsonb_agg(to_jsonb(r) ORDER BY to_jsonb(r)::text),'[]'::jsonb) FROM "+t+" r)").collect(Collectors.joining(","));return jdbc.queryForObject("SELECT encode(sha256(convert_to(jsonb_build_object("+pairs+")::text,'UTF8')),'hex')",String.class);}
    private String taskFingerprint(){return jdbc.queryForObject("SELECT encode(sha256(convert_to(jsonb_agg(to_jsonb(t) ORDER BY id)::text,'UTF8')),'hex') FROM production_task t WHERE id IN (?,?)",String.class,tasks.getFirst(),tasks.getLast());}
    private int readTask(HttpClient client,UUID id)throws Exception{var response=get(client,"/api/v1/tasks/"+id);assertStatus(response,200);return response.statusCode();}
    private List<String> verifyEverySurvivingManagerAccess()throws Exception{List<String> survivors=jdbc.query("SELECT username FROM app_user u JOIN user_role ur ON ur.user_id=u.id WHERE u.active AND ur.role_id=? ORDER BY u.id",(r,i)->r.getString(1).substring(prefix.length()),managerRole);for(String suffix:survivors)usable(login(suffix));assertFalse(survivors.isEmpty());return survivors.stream().map(n->n+":login=200,users=200,roles=200").toList();}
    private void usable(HttpClient client)throws Exception{assertStatus(get(client,"/api/v1/admin/users"),200);assertStatus(get(client,"/api/v1/admin/roles"),200);var me=object(get(client,"/api/v1/auth/me").body());assertEquals(true,me.get("protectedManager"));assertEquals(false,me.get("mustChangePassword"));assertTrue(((List<?>)me.get("permissions")).containsAll(List.of("users.manage","roles.manage")));}
    private void assertProtectedCore(){assertTrue(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM app_role WHERE code='SYSTEM_MANAGER' AND protected)",Boolean.class));assertTrue(grants().containsAll(List.of("users.manage","roles.manage")));}
    private int activeManagers(){return jdbc.queryForObject("SELECT count(*) FROM app_user u JOIN user_role ur ON ur.user_id=u.id JOIN app_role r ON r.id=ur.role_id WHERE u.active AND r.code='SYSTEM_MANAGER' AND r.protected",Integer.class);}
    private int loginEligibleManagers(){return jdbc.queryForObject("SELECT count(*) FROM app_user u JOIN user_role ur ON ur.user_id=u.id JOIN app_role r ON r.id=ur.role_id WHERE u.active AND r.code='SYSTEM_MANAGER' AND r.protected AND (NOT u.must_change_password OR u.temporary_credential_expires_at IS NULL OR u.temporary_credential_expires_at>clock_timestamp())",Integer.class);}
    private UUID role(String code){return jdbc.queryForObject("SELECT id FROM app_role WHERE code=?",UUID.class,code);}
    private List<String> grants(){return jdbc.query("SELECT permission_key FROM role_permission WHERE role_id=? ORDER BY permission_key",(r,i)->r.getString(1),managerRole);}
    private UUID user(String suffix,UUID role){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES (?,?,?,'مستخدم تحقق معزول',?,false)",id,prefix+suffix,prefix+suffix,passwords.hash(password.toCharArray()));jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",UUID.randomUUID(),id,role);fixtureUsers.add(id);return id;}
    private void actor(UUID id){long version=jdbc.queryForObject("SELECT auth_version FROM app_user WHERE id=?",Long.class,id);SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(new SessionActor(id,version),null,List.of()));}
    private long userVersion(UUID id){return jdbc.queryForObject("SELECT version FROM app_user WHERE id=?",Long.class,id);}
    private long roleVersion(UUID id){return jdbc.queryForObject("SELECT version FROM app_role WHERE id=?",Long.class,id);}
    private Map<String,Object> roleBody(List<String> keys){return Map.of("nameAr",originalName,"descriptionAr",originalDescription,"permissionKeys",keys);}
    private Map<String,Object> taskRoleBody(List<String> keys){return Map.of("nameAr","فني معزول","descriptionAr","فني معزول","permissionKeys",keys);}
    private MoneyAmount money(String value){return new MoneyAmount(new BigDecimal(value));}
    private Connection observer()throws Exception{return DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),"postgres","disposable-trust-only");}
    private int pid(Connection connection)throws Exception{try(var sql=connection.createStatement();var row=sql.executeQuery("SELECT pg_backend_pid()")){assertTrue(row.next());return row.getInt(1);}}
    private void evidence(String name,Map<String,Object> facts,String state)throws Exception{Map<String,Object> value=new LinkedHashMap<>(facts);value.put("instruction",21);value.put("state",state);value.put("name",name);value.put("runId",System.getenv("ROWAD_ADMIN_RACE_RUN_ID"));value.put("requests",requests);value.put("productionTouched",false);value.put("genericAuditDispatchRequired",false);Files.writeString(root.resolve(name+".json"),json.writeValueAsString(value));}
    private void record(String method,String path,HttpResponse<byte[]> response){requests.add(Map.of("method",method,"path",path,"status",response.statusCode()));}
    private HttpClient client()throws Exception{KeyStore trust=KeyStore.getInstance("PKCS12");try(var input=Files.newInputStream(keyStore)){trust.load(input,TLS_PASSWORD.toCharArray());}var factory=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());factory.init(trust);SSLContext tls=SSLContext.getInstance("TLS");tls.init(null,factory.getTrustManagers(),null);return HttpClient.newBuilder().sslContext(tls).cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(10)).build();}
    private HttpClient login(String suffix)throws Exception{return login(suffix,password);}
    private HttpClient login(String suffix,String secret)throws Exception{var client=client();assertStatus(loginResponse(client,suffix,secret),200);return client;}
    private HttpResponse<byte[]> loginResponse(HttpClient client,String suffix,String secret)throws Exception{return send(client,"POST","/api/v1/auth/login",Map.of("username",prefix+suffix,"password",secret),null);}
    private HttpResponse<byte[]> send(HttpClient client,String method,String path,Map<String,?> body,Long version)throws Exception{var response=client.send(request(client,method,path,body,version),HttpResponse.BodyHandlers.ofByteArray());if(!path.startsWith("/api/v1/auth/"))record(method,path,response);return response;}
    private HttpRequest request(HttpClient client,String method,String path,Map<String,?> body,Long version)throws Exception{var csrf=get(client,"/api/v1/auth/csrf");assertStatus(csrf,200);var token=object(csrf.body());String base="https://127.0.0.1:"+port;var builder=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(45)).header(token.get("headerName").toString(),token.get("token").toString()).header("Origin",base).header("Idempotency-Key",UUID.randomUUID().toString()).header("Content-Type","application/json");if(version!=null)builder.header("If-Match","\""+version+"\"");return builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();}
    private HttpResponse<byte[]> get(HttpClient client,String path)throws Exception{return client.send(HttpRequest.newBuilder(URI.create("https://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(30)).GET().build(),HttpResponse.BodyHandlers.ofByteArray());}
    @SuppressWarnings("unchecked") private Map<String,Object> object(byte[] bytes){return json.readValue(bytes,Map.class);}
    private String statusText(HttpResponse<byte[]> response){return response.statusCode()+" "+new String(response.body(),java.nio.charset.StandardCharsets.UTF_8);}
    private void assertStatus(HttpResponse<byte[]> response,int status){assertEquals(status,response.statusCode(),()->statusText(response));}
    private void assertError(HttpResponse<byte[]> response,int status,String code){assertStatus(response,status);assertEquals(code,object(response.body()).get("code"));}
}

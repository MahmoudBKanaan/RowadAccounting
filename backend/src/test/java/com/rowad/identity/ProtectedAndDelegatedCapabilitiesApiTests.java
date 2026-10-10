package com.rowad.identity;

import com.rowad.complaints.ComplaintService;
import com.rowad.orders.*;
import com.rowad.payments.PaymentService;
import com.rowad.shared.api.*;
import com.rowad.testing.DisposableDatabaseGuard;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Real TLS/cookies/CSRF/controllers/services/current PostgreSQL, without MockMvc.
 * Only marked disposable fixtures may construct otherwise forbidden grant states. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named="ROWAD_CAPABILITY_VERIFY_RUN_ID",matches="[a-f0-9]{32}")
class ProtectedAndDelegatedCapabilitiesApiTests {
    private static final String TLS_PASSWORD="Manager-TLS-Test-2026!";
    private static Path root, keyStore, commands, manifests;
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordService passwords;
    @Autowired ObjectMapper json;
    @Autowired OrderService orders;
    @Autowired PaymentService payments;
    @Autowired ComplaintService complaints;
    private UUID managerRole, employeeRole, impostorRole, blankRole, manager, secondManager, creator, cashier, impostor, blank, item, paidOrder, reviewOrder, complaint;
    private String prefix, password;
    private List<String> originalGrants;
    private final List<Map<String,Object>> requests=new ArrayList<>();
    private static final Map<String,String> PROTECTED=Map.of("refund","refunds.confirm","users","users.manage","roles","roles.manage","review","orders.review","complaints","complaints.read","operations","operations.read");

    @DynamicPropertySource static void destination(DynamicPropertyRegistry properties) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        root=Path.of(System.getenv("ROWAD_CAPABILITY_VERIFY_ROOT")).toRealPath();
        assertEquals(Path.of("C:/RowadBuildCache/disposable/capability-guards").toRealPath(),root.getParent());
        assertEquals(root.resolve("cluster"),Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath());
        assertEquals(System.getenv("ROWAD_CAPABILITY_VERIFY_RUN_ID"),Files.readString(root.resolve("ROWAD_CAPABILITY_VERIFY.marker")).trim());
        keyStore=root.resolve("loopback.p12").toRealPath();
        commands=Files.createDirectory(root.resolve("commands")); manifests=Files.createDirectory(root.resolve("host-status"));
        properties.add("server.ssl.enabled",()->true);
        properties.add("server.ssl.key-store",()->keyStore.toUri().toString());
        properties.add("server.ssl.key-store-type",()->"PKCS12");
        properties.add("server.ssl.key-store-password",()->TLS_PASSWORD);
        properties.add("rowad.backup.command-root",()->commands.toString());
        properties.add("rowad.backup.command-status-manifest",()->manifests.resolve("rowad-backup-command.properties").toString());
        properties.add("rowad.backup.status-manifest",()->manifests.resolve("rowad-backup-status.properties").toString());
        properties.add("rowad.host.status-manifest",()->"");
        properties.add("rowad.backup.disk-status-manifest",()->"");
        properties.add("ROWAD_RENDERER_JAR",()->"");
    }
    @BeforeEach void prepareIsolatedFixtures() throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        managerRole=role("SYSTEM_MANAGER");employeeRole=role("EMPLOYEE");
        originalGrants=jdbc.query("SELECT permission_key FROM role_permission WHERE role_id=? ORDER BY permission_key",(r,i)->r.getString(1),managerRole);
        assertTrue(originalGrants.containsAll(PROTECTED.values()));
        prefix="cap20_"+UUID.randomUUID().toString().replace("-","")+"_";password="Aa1!"+UUID.randomUUID();
        manager=user("manager",managerRole);secondManager=user("second",managerRole);creator=user("creator",employeeRole);cashier=user("cashier",role("CASHIER"));
        impostorRole=fixtureRole("SYSTEM_MANAGER_"+UUID.randomUUID().toString().replace("-","").toUpperCase(),PROTECTED.values());
        blankRole=fixtureRole("EMPTY_"+UUID.randomUUID().toString().replace("-","").toUpperCase(),List.of());
        impostor=user("impostor",impostorRole);blank=user("blank",blankRole);
        item=UUID.randomUUID();jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES (?,'صنف تحقق صلاحيات',?,'PRODUCT','قطعة',115.00,true)",item,UUID.fromString("00000000-0000-4000-8000-000000000001"));
        actor(creator);paidOrder=order();reviewOrder=order();
        complaint=complaints.create(new ComplaintService.CreateRequest(false,"OTHER","شكوى تحقق صلاحيات","محتوى معزول",List.of())).id();
        actor(cashier);payments.confirm(paidOrder,money("115.00"),UUID.randomUUID().toString());SecurityContextHolder.clearContext();
        assertFalse(Files.exists(commands.resolve("request.pending")));
        String now=Instant.now().toString();
        // Synthetic host status only, no real repository or host worker is connected.
        Files.writeString(manifests.resolve("rowad-backup-worker.properties"),"schemaVersion=1\ncheckedAtUtc="+now+"\n");
        Files.writeString(manifests.resolve("rowad-backup-status.properties"),"schemaVersion=1\nbackupState=SUCCEEDED\nlastAttemptAtUtc="+now+"\nlastSuccessfulAtUtc="+now+"\nrestoreTestState=NOT_PERFORMED\n");
    }
    @AfterEach void restoreFixtureGrantsOnly() {
        SecurityContextHolder.clearContext();DisposableDatabaseGuard.verifyEnvironmentAndServer();
        if(originalGrants!=null){jdbc.update("DELETE FROM role_permission WHERE role_id=?",managerRole);for(String key:originalGrants)jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) VALUES (?,?,?)",UUID.randomUUID(),managerRole,key);}
    }

    @ParameterizedTest @ValueSource(strings={"refund","users","roles","review","complaints","operations"})
    void protectedActionRequiresMembershipAndExplicitGrant(String family) throws Exception {
        String grant=PROTECTED.get(family);
        HttpClient grantOnly=login("impostor"),neither=login("blank"),member=login("manager");
        identity(grantOnly,false,grant,true);identity(neither,false,grant,false);identity(member,true,grant,true);
        String before=fingerprint();
        exercise(family,grantOnly,403);exercise(family,neither,403);exercise(family,client(),401);
        assertEquals(before,fingerprint());assertFalse(Files.exists(commands.resolve("request.pending")));
        // Core grants cannot be removed through valid administration. Force only
        // this disposable fixture state to independently prove the second guard.
        jdbc.update("DELETE FROM role_permission WHERE role_id=? AND permission_key=?",managerRole,grant);
        identity(member,true,grant,false);before=fingerprint();exercise(family,member,403);
        assertEquals(before,fingerprint());assertFalse(Files.exists(commands.resolve("request.pending")));
        jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) VALUES (?,?,?)",UUID.randomUUID(),managerRole,grant);
        identity(member,true,grant,true);exercise(family,member,0);
        evidence("protected-"+family,Map.of("requiredGrant",grant,"matrixCombinations",4,"grantOnlyDenied",true,"membershipOnlyDenied",true,"neitherDenied",true,"membershipAndGrantAllowed",true,"anonymousDenied",true,"deniedBusinessAndIdentityRowsUnchanged",true,"deniedHostCommandsAbsent",true,"sqlAdversarialFixtureOnly",true));
    }
    private record Call(String method,String path,Map<String,?> body,UUID versionTarget,String versionTable,int success) {}
    private Call call(String method,String path,Map<String,?> body,UUID target,String table,int success){return new Call(method,path,body,target,table,success);}
    private List<Call> calls(String family) {
        return switch(family){
            case "refund"->List.of(call("POST","/api/v1/orders/"+paidOrder+"/refund",Map.of("note","سبب محفوظ"),null,null,200));
            case "users"->List.of(call("GET","/api/v1/admin/users",Map.of(),null,null,200),call("POST","/api/v1/admin/users",Map.of("username",prefix+"api_new","displayName","مستخدم معزول","roleIds",List.of(employeeRole)),null,null,201),call("PATCH","/api/v1/admin/users/"+creator,Map.of("displayName","اسم معدل"),creator,"app_user",200),call("POST","/api/v1/admin/users/"+creator+"/reset-password",Map.of(),null,null,200),call("DELETE","/api/v1/admin/users/"+creator,Map.of(),creator,"app_user",204));
            case "roles"->List.of(call("GET","/api/v1/admin/roles",Map.of(),null,null,200),call("GET","/api/v1/admin/permissions",Map.of(),null,null,200),call("POST","/api/v1/admin/roles",roleBody("CUSTOM_"+UUID.randomUUID().toString().replace("-","").toUpperCase(),List.of("catalog.manage")),null,null,201),call("PUT","/api/v1/admin/roles/"+blankRole,Map.of("nameAr","دور معدل","descriptionAr","معزول","permissionKeys",List.of("catalog.manage")),blankRole,"app_role",200));
            case "review"->List.of(call("GET","/api/v1/order-reviews",Map.of(),null,null,200),call("GET","/api/v1/order-reviews/"+reviewOrder,Map.of(),null,null,200),call("POST","/api/v1/order-reviews/"+reviewOrder+"/decision",Map.of("action","INVESTIGATE","note","سبب تحقيق مطلوب"),reviewOrder,"review",200));
            case "complaints"->List.of(call("GET","/api/v1/complaints",Map.of(),null,null,200),call("POST","/api/v1/complaints/"+complaint+"/decision",Map.of("status","ACCEPTED","reply","رد مطلوب","version",0),null,null,200));
            case "operations"->List.of(call("GET","/api/v1/admin/operations",Map.of(),null,null,200),call("POST","/api/v1/admin/operations/backup",Map.of(),null,null,202),call("POST","/api/v1/admin/operations/restore-verify",Map.of(),null,null,202));
            default->throw new IllegalArgumentException(family);
        };
    }
    private void exercise(String family,HttpClient client,int denied) throws Exception {
        for(Call command:calls(family)){
            Long version=command.versionTarget()==null?null:jdbc.queryForObject("SELECT "+(command.versionTable().equals("review")?"review_version":"version")+" FROM "+(command.versionTable().equals("review")?"sales_order":command.versionTable())+" WHERE id=?",Long.class,command.versionTarget());
            var response=command.method().equals("GET")?get(client,command.path()):send(client,command.method(),command.path(),command.body(),version);
            expect(response,denied==0?command.success():denied,command.method(),command.path());
            if(denied==0&&family.equals("operations")&&command.method().equals("POST")){
                String action=command.path().endsWith("backup")?"BACKUP":"RESTORE_VERIFY";
                assertEquals(action,object(response.body()).get("action"));assertEquals("QUEUED",object(response.body()).get("state"));
                assertTrue(Files.readString(commands.resolve("request.pending")).contains("action="+action+"\n"));
                assertTrue(commands.toRealPath().startsWith(root));
                Files.move(commands.resolve("request.pending"),root.resolve("queued-"+action+"-"+UUID.randomUUID()+".properties"));
            }
        }
        if(denied==0&&family.equals("roles")){
            UUID unassigned=UUID.fromString(object(send(client,"POST","/api/v1/admin/roles",roleBody("DELETE_"+UUID.randomUUID().toString().replace("-","").toUpperCase(),List.of()),null).body()).get("id").toString());
            expect(send(client,"DELETE","/api/v1/admin/roles/"+unassigned,Map.of(),version("app_role",unassigned)),204,"DELETE","/api/v1/admin/roles/"+unassigned);
        }
        if(denied!=0&&family.equals("roles"))expect(send(client,"DELETE","/api/v1/admin/roles/"+blankRole,Map.of(),version("app_role",blankRole)),denied,"DELETE","/api/v1/admin/roles/"+blankRole);
    }

    @ParameterizedTest @ValueSource(strings={"refunds.confirm","orders.review","complaints.read"})
    void protectedGrantsCannotBeDelegatedByRoleCreateOrUpdate(String key) throws Exception {
        HttpClient admin=login("manager");String before=fingerprint();
        String code=switch(key){case "refunds.confirm"->"REFUND_MANAGER_ONLY";case "orders.review"->"REVIEW_MANAGER_ONLY";default->"COMPLAINT_MANAGER_ONLY";};
        var create=send(admin,"POST","/api/v1/admin/roles",roleBody("ILLEGAL_"+UUID.randomUUID().toString().replace("-","").toUpperCase(),List.of(key)),null);
        expect(create,409,"POST","/api/v1/admin/roles");assertEquals(code,object(create.body()).get("code"));
        var update=send(admin,"PUT","/api/v1/admin/roles/"+blankRole,Map.of("nameAr","مدير النظام","descriptionAr","معزول","permissionKeys",List.of(key)),version("app_role",blankRole));
        expect(update,409,"PUT","/api/v1/admin/roles/"+blankRole);assertEquals(code,object(update.body()).get("code"));
        assertEquals(before,fingerprint());evidence("delegation-refused-"+key,Map.of("requiredGrant",key,"createStatus",409,"updateStatus",409,"code",code,"rowsUnchanged",true));
    }

    @Test void customNamedManagerAssignedThroughApiStillCannotManageProtectedActions() throws Exception {
        HttpClient admin=login("manager");
        var created=send(admin,"POST","/api/v1/admin/roles",roleBody("NAMED_MANAGER_"+UUID.randomUUID().toString().replace("-","").toUpperCase(),List.of("users.manage","roles.manage","operations.read")),null);
        expect(created,201,"POST","/api/v1/admin/roles");var result=object(created.body());assertEquals(false,result.get("protectedRole"));assertEquals("مدير النظام",result.get("nameAr"));
        UUID custom=UUID.fromString(result.get("id").toString());HttpClient old=login("blank");
        expect(send(admin,"PATCH","/api/v1/admin/users/"+blank,Map.of("roleIds",List.of(custom)),version("app_user",blank)),200,"PATCH","/api/v1/admin/users/"+blank);
        expect(get(old,"/api/v1/auth/me"),401,"GET","/api/v1/auth/me");HttpClient assigned=login("blank");
        for(String grant:List.of("users.manage","roles.manage","operations.read"))identity(assigned,false,grant,true);
        String before=fingerprint();for(String family:List.of("users","roles","operations"))exercise(family,assigned,403);
        assertEquals(before,fingerprint());assertFalse(Files.exists(commands.resolve("request.pending")));
        evidence("custom-named-manager-assignment",Map.of("createdThroughApi",true,"assignedThroughApi",true,"protectedRole",false,"protectedManager",false,"membershipStillRequired",true,"oldSessionRevoked",true,"deniedRowsUnchanged",true));
    }

    @Test void userCreationAndRoleAssignmentRequireBothCoreGrants() throws Exception {
        HttpClient member=login("manager");
        for(String missing:List.of("users.manage","roles.manage")){
            jdbc.update("DELETE FROM role_permission WHERE role_id=? AND permission_key=?",managerRole,missing);identity(member,true,missing,false);
            String before=fingerprint();
            expect(send(member,"POST","/api/v1/admin/users",Map.of("username",prefix+"blocked","displayName","غير مسموح","roleIds",List.of(employeeRole)),null),403,"POST","/api/v1/admin/users");
            expect(send(member,"PATCH","/api/v1/admin/users/"+blank,Map.of("roleIds",List.of(employeeRole)),version("app_user",blank)),403,"PATCH","/api/v1/admin/users/"+blank);
            assertEquals(before,fingerprint());
            expect(get(member,"/api/v1/admin/users"),missing.equals("users.manage")?403:200,"GET","/api/v1/admin/users");
            expect(get(member,"/api/v1/admin/roles"),missing.equals("roles.manage")?403:200,"GET","/api/v1/admin/roles");
            if(missing.equals("roles.manage"))expect(send(member,"PATCH","/api/v1/admin/users/"+blank,Map.of("displayName","تعديل بيانات فقط"),version("app_user",blank)),200,"PATCH","/api/v1/admin/users/"+blank);
            jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) VALUES (?,?,?)",UUID.randomUUID(),managerRole,missing);
        }
        evidence("user-role-assignment-both-core-grants",Map.of("usersManageMissingDenied",true,"rolesManageMissingDenied",true,"userMetadataOnlyNeedsUsersManage",true,"deniedAssignmentsUnchanged",true));
    }

    @ParameterizedTest @ValueSource(strings={"catalog.manage","settings.manage","reports.read","reports.export"})
    void independentlyDelegatedGrantsWorkWithoutManagerMembershipAndRevoke(String grant) throws Exception {
        HttpClient admin=login("manager"),old=login("blank");
        var created=send(admin,"POST","/api/v1/admin/roles",roleBody("DELEGATE_"+UUID.randomUUID().toString().replace("-","").toUpperCase(),List.of(grant)),null);expect(created,201,"POST","/api/v1/admin/roles");
        UUID custom=UUID.fromString(object(created.body()).get("id").toString());
        expect(send(admin,"PATCH","/api/v1/admin/users/"+blank,Map.of("roleIds",List.of(custom)),version("app_user",blank)),200,"PATCH","/api/v1/admin/users/"+blank);
        expect(get(old,"/api/v1/auth/me"),401,"GET","/api/v1/auth/me");HttpClient delegated=login("blank");identity(delegated,false,grant,true);
        assertEquals(List.of(grant),object(get(delegated,"/api/v1/auth/me").body()).get("permissions"));
        delegatedRequests(delegated,grant,0);
        String before=fingerprint();exercise("operations",delegated,403);expect(get(delegated,"/api/v1/admin/users"),403,"GET","/api/v1/admin/users");expect(get(delegated,"/api/v1/admin/roles"),403,"GET","/api/v1/admin/roles");assertEquals(before,fingerprint());
        // Normal administration removes a non-core grant from the manager role.
        var reduced=originalGrants.stream().filter(g->!g.equals(grant)).toList();
        var managerMetadata=jdbc.queryForMap("SELECT name_ar,description_ar FROM app_role WHERE id=?",managerRole);
        expect(send(admin,"PUT","/api/v1/admin/roles/"+managerRole,Map.of("nameAr",managerMetadata.get("name_ar"),"descriptionAr",managerMetadata.get("description_ar"),"permissionKeys",reduced),version("app_role",managerRole)),200,"PUT","/api/v1/admin/roles/"+managerRole);
        expect(get(admin,"/api/v1/auth/me"),401,"GET","/api/v1/auth/me");HttpClient lacking=login("manager");identity(lacking,true,grant,false);
        before=fingerprint();delegatedRequests(lacking,grant,403);assertEquals(before,fingerprint());identity(delegated,false,grant,true);
        expect(send(lacking,"PUT","/api/v1/admin/roles/"+custom,Map.of("nameAr","تفويض ملغى","descriptionAr","معزول","permissionKeys",List.of()),version("app_role",custom)),200,"PUT","/api/v1/admin/roles/"+custom);
        expect(get(delegated,"/api/v1/auth/me"),401,"GET","/api/v1/auth/me");HttpClient revoked=login("blank");identity(revoked,false,grant,false);
        before=fingerprint();delegatedRequests(revoked,grant,403);assertEquals(before,fingerprint());
        evidence("delegated-"+grant,Map.of("requiredGrant",grant,"roleCreatedAndAssignedThroughApi",true,"protectedManager",false,"grantOnlyAllowed",true,"managerWithoutGrantDenied",true,"unrelatedProtectedActionsDenied",true,"oldAssignmentSessionRevoked",true,"grantRemovalSessionRevoked",true,"freshRevokedGrantDenied",true,"deniedRowsUnchanged",true));
    }
    private void delegatedRequests(HttpClient client,String grant,int denied) throws Exception {
        if(grant.equals("catalog.manage")){
            Map<String,Object> body=Map.of("nameAr","صنف مفوض","categoryId",UUID.fromString("00000000-0000-4000-8000-000000000001"),"kind","PRODUCT","unit","قطعة","grossPrice","25.00","active",true);
            var response=send(client,"POST","/api/v1/admin/catalog/items",body,null);expect(response,denied==0?201:denied,"POST","/api/v1/admin/catalog/items");
            UUID target=denied==0?UUID.fromString(object(response.body()).get("id").toString()):item;
            expect(send(client,"PUT","/api/v1/admin/catalog/items/"+target,body,version("catalog_item",target)),denied==0?200:denied,"PUT","/api/v1/admin/catalog/items/"+target);
            expect(send(client,"DELETE","/api/v1/admin/catalog/items/"+target,Map.of(),version("catalog_item",target)),denied==0?204:denied,"DELETE","/api/v1/admin/catalog/items/"+target);
            if(denied==0)expect(get(client,"/api/v1/admin/company"),403,"GET","/api/v1/admin/company");
        }else if(grant.equals("settings.manage")){
            expect(get(client,"/api/v1/admin/company"),denied==0?200:denied,"GET","/api/v1/admin/company");
            long version=jdbc.queryForObject("SELECT version FROM company_settings",Long.class);
            expect(send(client,"PUT","/api/v1/admin/company",Map.of("legalName","شركة معزولة","commercialRegistration","1234567890","vatRegistration","300000000000003","address","عنوان اختبار","phone","0512345678"),version),denied==0?200:denied,"PUT","/api/v1/admin/company");
            if(denied==0)expect(get(client,"/api/v1/reports/order-register"),403,"GET","/api/v1/reports/order-register");
        }else if(grant.equals("reports.read")){
            for(String type:List.of("order-register","current-financial-position","payment-refund-activity","sales-by-employee","products-services","internal-vat","task-overview","technician-activity"))expect(get(client,"/api/v1/reports/"+type+(type.equals("internal-vat")?"?dateBasis=issue":"")),denied==0?200:denied,"GET","/api/v1/reports/"+type);
            if(denied==0)expect(send(client,"POST","/api/v1/report-jobs",Map.of("type","order-register","filters",Map.of()),null),403,"POST","/api/v1/report-jobs");
        }else{
            var response=send(client,"POST","/api/v1/report-jobs",Map.of("type","order-register","filters",Map.of()),null);expect(response,denied==0?202:denied,"POST","/api/v1/report-jobs");
            if(denied==0){String id=object(response.body()).get("id").toString();expect(get(client,"/api/v1/report-jobs/"+id),200,"GET","/api/v1/report-jobs/"+id);expect(get(login("impostor"),"/api/v1/report-jobs/"+id),403,"GET","/api/v1/report-jobs/"+id);}
            if(denied==0)expect(get(client,"/api/v1/reports/order-register"),403,"GET","/api/v1/reports/order-register");
        }
    }
    private String fingerprint(){String pairs=List.of("app_user","app_role","user_role","role_permission","catalog_item","company_settings","sales_order","order_line","invoice","order_payment","receipt","order_refund","complaint","complaint_attachment","order_review_event","idempotency_record","report_job","report_job_dataset","report_job_dataset_part").stream().map(t->"'"+t+"',(SELECT coalesce(jsonb_agg(to_jsonb(r) ORDER BY to_jsonb(r)::text),'[]'::jsonb) FROM "+t+" r)").collect(java.util.stream.Collectors.joining(","));return jdbc.queryForObject("SELECT encode(sha256(convert_to(jsonb_build_object("+pairs+")::text,'UTF8')),'hex')",String.class);}
    private UUID order(){return orders.create(new OrderCreateRequestDto("عميل معزول","0512345678",null,null,"MANUAL",0,List.of(new OrderItemRequestDto(item,0L,new QuantityAmount(new BigDecimal("1.000")),null,money("115.00")))),UUID.randomUUID().toString()).resourceId();}
    private MoneyAmount money(String value){return new MoneyAmount(new BigDecimal(value));}
    private UUID role(String code){return jdbc.queryForObject("SELECT id FROM app_role WHERE code=?",UUID.class,code);}
    private UUID fixtureRole(String code,Collection<String> grants){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO app_role(id,code,name_ar,description_ar,protected) VALUES (?,?,'مدير النظام','معزول',false)",id,code);for(String key:grants)jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) VALUES (?,?,?)",UUID.randomUUID(),id,key);return id;}
    private UUID user(String suffix,UUID role){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES (?,?,?,'اختبار معزول',?,false)",id,prefix+suffix,prefix+suffix,passwords.hash(password.toCharArray()));jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",UUID.randomUUID(),id,role);return id;}
    private void actor(UUID id){long version=jdbc.queryForObject("SELECT auth_version FROM app_user WHERE id=?",Long.class,id);SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(new SessionActor(id,version),null,List.of()));}
    private long version(String table,UUID id){return jdbc.queryForObject("SELECT version FROM "+table+" WHERE id=?",Long.class,id);}
    private Map<String,Object> roleBody(String code,List<String> keys){return Map.of("code",code,"nameAr","مدير النظام","descriptionAr","معزول","permissionKeys",keys);}
    private void identity(HttpClient client,boolean member,String grant,boolean has)throws Exception{var response=get(client,"/api/v1/auth/me");assertStatus(response,200);var me=object(response.body());assertEquals(member,me.get("protectedManager"));assertEquals(has,((List<?>)me.get("permissions")).contains(grant));}
    private void evidence(String name,Map<String,Object> facts)throws Exception{Map<String,Object> value=new LinkedHashMap<>(facts);value.put("instruction",20);value.put("state","PASS");value.put("name",name);value.put("runId",System.getenv("ROWAD_CAPABILITY_VERIFY_RUN_ID"));value.put("requests",requests);value.put("productionTouched",false);value.put("hostWorkerExecuted",false);Files.writeString(root.resolve(name+".json"),json.writeValueAsString(value));}
    private void expect(HttpResponse<byte[]> response,int status,String method,String path){requests.add(Map.of("method",method,"path",path,"expectedStatus",status,"actualStatus",response.statusCode()));assertStatus(response,status);}
    private HttpClient client()throws Exception{KeyStore trust=KeyStore.getInstance("PKCS12");try(var input=Files.newInputStream(keyStore)){trust.load(input,TLS_PASSWORD.toCharArray());}var factory=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());factory.init(trust);SSLContext tls=SSLContext.getInstance("TLS");tls.init(null,factory.getTrustManagers(),null);return HttpClient.newBuilder().sslContext(tls).cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(10)).build();}
    private HttpClient login(String suffix)throws Exception{var client=client();assertStatus(send(client,"POST","/api/v1/auth/login",Map.of("username",prefix+suffix,"password",password),null),200);return client;}
    private HttpResponse<byte[]> send(HttpClient client,String method,String path,Map<String,?> body,Long version)throws Exception{var csrf=get(client,"/api/v1/auth/csrf");assertStatus(csrf,200);var token=object(csrf.body());String base="https://127.0.0.1:"+port;var builder=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(45)).header(token.get("headerName").toString(),token.get("token").toString()).header("Origin",base).header("Idempotency-Key",UUID.randomUUID().toString()).header("Content-Type","application/json");if(version!=null)builder.header("If-Match","\""+version+"\"");return client.send(builder.method(method,HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build(),HttpResponse.BodyHandlers.ofByteArray());}
    private HttpResponse<byte[]> get(HttpClient client,String path)throws Exception{return client.send(HttpRequest.newBuilder(URI.create("https://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(30)).GET().build(),HttpResponse.BodyHandlers.ofByteArray());}
    @SuppressWarnings("unchecked") private Map<String,Object> object(byte[] bytes){return json.readValue(bytes,Map.class);}
    private void assertStatus(HttpResponse<byte[]> response,int status){assertEquals(status,response.statusCode(),()->new String(response.body(),java.nio.charset.StandardCharsets.UTF_8));}
}

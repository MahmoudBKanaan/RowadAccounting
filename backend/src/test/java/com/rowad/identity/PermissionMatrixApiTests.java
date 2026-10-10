package com.rowad.identity;

import com.rowad.complaints.ComplaintService;
import com.rowad.documents.InvoiceService;
import com.rowad.orders.OrderService;
import com.rowad.payments.PaymentService;
import com.rowad.shared.api.*;
import com.rowad.tasks.*;
import com.rowad.tasks.files.*;
import com.rowad.testing.DisposableDatabaseGuard;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.stream.Stream;
import javax.net.ssl.*;
import org.apache.pdfbox.pdmodel.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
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

/** Executable, explicit expected matrix. Real HTTPS rather than mock or navigation checks.
 * Fixture construction is confined to the physically proven native disposable server.
 * SQL adversarial grants and synthetic PDF caches are fixtures, not production configuration. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named="ROWAD_PERMISSION_MATRIX_RUN_ID",matches="[a-f0-9]{32}")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PermissionMatrixApiTests {
    private static final String TLS_PASSWORD="Manager-TLS-Test-2026!";
    private static Path root,keyStore,evidence,artifacts;
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired PasswordService passwords;
    @Autowired OrderService orders;
    @Autowired InvoiceService invoices;
    @Autowired PaymentService payments;
    @Autowired TaskDraftService tasks;
    @Autowired TaskExecutionService execution;
    @Autowired TemporaryUploadService uploads;
    @Autowired ComplaintService complaints;
    record Principal(String id,List<String> roles,boolean active,boolean protectedManager,
            Set<String> expectedPermissions,String orderScope,String taskScope,String documentScope) {
        boolean has(String grant){return expectedPermissions.contains(grant);}
        boolean protectedGrant(String grant){return protectedManager&&has(grant);}
    }
    record Fixture(UUID draft,UUID issueDraft,UUID paid,List<UUID> lines,List<UUID> taskIds,
            List<UUID> taskFiles,UUID complaint,UUID complaintFile,UUID invoice,UUID receipt) {}
    private List<Principal> matrix;
    private final Map<String,UUID> users=new LinkedHashMap<>(),roles=new LinkedHashMap<>();
    private final Map<String,HttpClient> clients=new LinkedHashMap<>();
    private final Map<String,Fixture> own=new LinkedHashMap<>(),foreign=new LinkedHashMap<>();
    private final Map<String,UUID> jobs=new LinkedHashMap<>();
    private final Set<UUID> allOrders=new LinkedHashSet<>(),allTasks=new LinkedHashSet<>(),allComplaints=new LinkedHashSet<>();
    private final List<Map<String,Object>> requests=new ArrayList<>();
    private final Set<String> covered=new TreeSet<>();
    private String prefix,password;
    private UUID item,anchor;
    private byte[] pdf;
    private int caseStart;

    @DynamicPropertySource static void destination(DynamicPropertyRegistry properties)throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        root=Path.of(System.getenv("ROWAD_PERMISSION_MATRIX_ROOT")).toRealPath();
        assertEquals(Path.of("C:/RowadBuildCache/disposable/permission-matrix").toRealPath(),root.getParent());
        assertEquals(root.resolve("cluster"),Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath());
        assertEquals(System.getenv("ROWAD_PERMISSION_MATRIX_RUN_ID"),Files.readString(root.resolve("ROWAD_FRESH_MIGRATION.marker")).trim());
        keyStore=root.resolve("loopback.p12").toRealPath();
        artifacts=Files.createDirectory(root.resolve("report-artifacts"));
        evidence=Files.createDirectory(Path.of(System.getenv("ROWAD_TEST_EVIDENCE_DIR")).resolve("permission-matrix"));
        properties.add("server.ssl.enabled",()->true);
        properties.add("server.ssl.key-store",()->keyStore.toUri().toString());
        properties.add("server.ssl.key-store-type",()->"PKCS12");
        properties.add("server.ssl.key-store-password",()->TLS_PASSWORD);
        properties.add("ROWAD_RENDERER_JAR",()->"");
        properties.add("ROWAD_REPORT_TEMP_ROOT",()->artifacts.toString());
        properties.add("rowad.backup.command-root",()->root.resolve("commands").toString());
        for(String key:List.of("rowad.backup.command-status-manifest","rowad.backup.status-manifest","rowad.host.status-manifest","rowad.backup.disk-status-manifest"))properties.add(key,()->"");
    }

    @BeforeAll @SuppressWarnings("unchecked") void fixtures()throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        Map<String,Object> spec=json.readValue(getClass().getResourceAsStream("/qualification/permission-matrix.json"),Map.class);
        matrix=((List<Map<String,Object>>)spec.get("principals")).stream().map(row->new Principal((String)row.get("id"),(List<String>)row.get("roles"),(Boolean)row.get("active"),(Boolean)row.get("protectedManager"),new TreeSet<>((List<String>)row.get("expectedPermissions")),(String)row.get("orderScope"),(String)row.get("taskScope"),(String)row.get("documentScope"))).toList();
        assertEquals(24,matrix.size());
        var expectedRoles=(Map<String,List<String>>)spec.get("expectedRoles");
        prefix="m41_"+UUID.randomUUID().toString().replace("-","").substring(0,16)+"_";password="Aa1!"+UUID.randomUUID();
        try(var document=new PDDocument();var bytes=new ByteArrayOutputStream()){document.addPage(new PDPage());document.save(bytes);pdf=bytes.toByteArray();}
        for(var entry:expectedRoles.entrySet()) {
            UUID id;
            if(Set.of("EMPLOYEE","CASHIER","TECHNICIAN","SYSTEM_MANAGER").contains(entry.getKey())) {
                id=jdbc.queryForObject("SELECT id FROM app_role WHERE code=?",UUID.class,entry.getKey());
                assertEquals(new TreeSet<>(entry.getValue()),new TreeSet<>(jdbc.query("SELECT permission_key FROM role_permission WHERE role_id=?",(r,i)->r.getString(1),id)),"Explicit built-in grant baseline: "+entry.getKey());
            }else{
                id=UUID.randomUUID();jdbc.update("INSERT INTO app_role(id,code,name_ar,description_ar,protected) VALUES (?,?,'مدير النظام','مصفوفة معزولة',false)",id,"M41_"+entry.getKey());
                for(String grant:entry.getValue())jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) VALUES (?,?,?)",UUID.randomUUID(),id,grant);
            }
            roles.put(entry.getKey(),id);
        }
        for(Principal p:matrix)users.put(p.id(),user(p.id(),p.roles()));
        anchor=user("foreign_anchor",List.of("EMPLOYEE","CASHIER","TECHNICIAN"));
        item=UUID.randomUUID();jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES (?,'صنف مصفوفة',?,'PRODUCT','قطعة',115.00,true)",item,UUID.fromString("00000000-0000-4000-8000-000000000001"));
        for(Principal p:matrix) {
            UUID owner=users.get(p.id());boolean temporarilyEmployee=!p.roles().contains("EMPLOYEE");UUID temporary=UUID.randomUUID();
            if(temporarilyEmployee)jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",temporary,owner,roles.get("EMPLOYEE"));
            own.put(p.id(),fixture(owner,false));
            if(temporarilyEmployee)jdbc.update("DELETE FROM user_role WHERE id=?",temporary);
            foreign.put(p.id(),fixture(anchor,true));
        }
        SecurityContextHolder.clearContext();
        for(Principal p:matrix){HttpClient client=login(p.id(),200);clients.put(p.id(),client);identity(client,p);}
        for(Principal p:matrix)if(!p.active()){
            UUID id=users.get(p.id());expect(send(clients.get("manager_a"),"PATCH","/api/v1/admin/users/"+id,Map.of("active",false),version("app_user",id)),200,"PATCH","/api/v1/admin/users/"+id);
            expect(get(clients.get(p.id()),"/api/v1/auth/me"),401,"GET","/api/v1/auth/me");login(p.id(),401);
        }
        Files.writeString(evidence.resolve("fixture-facts.json"),json.writeValueAsString(Map.of("principals",24,"orders",allOrders.size(),"tasks",allTasks.size(),"complaints",allComplaints.size(),"twoProtectedManagersVerified",true,"temporaryEmployeeGrantsRemovedBeforeLogin",true,"protectedGrantRoleSqlFixtureOnly",true,"syntheticPdfCaches",true,"productionTouched",false)));
    }
    Stream<Principal> principals(){return matrix.stream();}
    @BeforeEach void begin(){caseStart=requests.size();}
    @AfterEach void clear(){SecurityContextHolder.clearContext();}

    @Order(1) @ParameterizedTest(name="{0}") @MethodSource("principals")
    void recordScopesAndBinaryDownloads(Principal p)throws Exception {
        HttpClient c=clients.get(p.id());Fixture a=own.get(p.id()),b=foreign.get(p.id());
        readFamily(c,p,"orders",p.orderScope(),a.draft(),b.draft(),Set.of(a.draft(),a.issueDraft(),a.paid()),allOrders);
        readFamily(c,p,"tasks",p.taskScope(),a.taskIds().getFirst(),b.taskIds().getFirst(),new HashSet<>(a.taskIds()),allTasks);
        for(int i=0;i<2;i++) {
            Fixture f=i==0?a:b;int status=scopeStatus(p,p.taskScope(),i==0);
            var response=get(c,"/api/v1/files/"+f.taskFiles().getFirst()+"/download");expect(response,status,"GET","task-file-download");
            if(status==200)assertEquals(sha(pdf),sha(response.body()));
            if(scopeStatus(p,p.taskScope(),i==0)==200){var detail=object(get(c,"/api/v1/tasks/"+f.taskIds().getFirst()).body());var line=maps(detail,"items").getFirst();assertEquals(p.has("orders.read.all")||(i==0&&p.has("orders.read.own")),line.get("grossAmount")!=null,"Report grants must not unlock task money");}
            for(String kind:List.of("invoices","receipts")) {
                String path="/api/v1/"+kind+"/"+(kind.equals("invoices")?f.invoice():f.receipt())+"/pdf";response=get(c,path);status=scopeStatus(p,p.documentScope(),i==0);expect(response,status,"GET",path);
                if(status==200){assertTrue(new String(response.body(),java.nio.charset.StandardCharsets.ISO_8859_1).startsWith("%PDF-"));assertEquals("application/pdf",response.headers().firstValue("content-type").orElse(""));}
            }
        }
        String path="/api/v1/complaints/mine?size=100";var response=get(c,path);expect(response,p.active()?200:401,"GET",path);if(p.active())assertEquals(Set.of(a.complaint()),ids(object(response.body()),"items"));
        for(int i=0;i<2;i++) {
            Fixture f=i==0?a:b;boolean allowed=i==0||p.protectedGrant("complaints.read");int status=!p.active()?401:allowed?200:403;
            path="/api/v1/complaints/"+f.complaint();expect(get(c,path),status,"GET",path);
            path+="/files/"+f.complaintFile();response=get(c,path);expect(response,!p.active()?401:allowed?200:404,"GET",path);if(p.active()&&allowed)assertEquals(sha(pdf),sha(response.body()));
        }
        path="/api/v1/complaints?status=PENDING&size=100";response=get(c,path);expect(response,!p.active()?401:p.protectedGrant("complaints.read")?200:403,"GET",path);
        if(p.active()&&p.protectedGrant("complaints.read"))assertEquals(allComplaints,pagedIds(c,"/api/v1/complaints?status=PENDING","items"));
        path="/api/v1/tasks/order-items?orderId="+a.paid();expect(get(c,path),permit(p,"tasks.create",200),"GET",path);
        path="/api/v1/tasks/order-items?orderId="+b.paid();expect(get(c,path),!p.active()?401:p.has("tasks.create")?404:403,"GET",path);
        covered.addAll(Set.of("orders.read.own","orders.read.all","tasks.read.own","tasks.read.all","documents.print.own","documents.print.all"));
        save("scopes-"+p.id(),Map.of("principal",p.id(),"orderScope",p.orderScope(),"taskScope",p.taskScope(),"documentScope",p.documentScope(),"foreignIdsTested",true,"binaryHashesCompared",true,"taskMoneyIndependentOfReportGrant",true));
    }

    @Order(2) @ParameterizedTest(name="{0}") @MethodSource("principals")
    void mutationAndProtectedCapabilityCells(Principal p)throws Exception {
        HttpClient c=clients.get(p.id());Fixture a=own.get(p.id()),b=foreign.get(p.id());String path="/api/v1/orders";
        var response=send(c,"POST",path,orderBody(),null);expect(response,permit(p,"orders.create",201),"POST",path);
        if(response.statusCode()==201){UUID created=id(response);allOrders.add(created);assertEquals(users.get(p.id()),jdbc.queryForObject("SELECT created_by FROM sales_order WHERE id=?",UUID.class,created));}
        for(int i=0;i<2;i++){
            Fixture f=i==0?a:b;path="/api/v1/orders/"+f.draft();int update=!p.active()?401:i==0&&p.has("orders.update.own")?200:403;
            expect(send(c,"PUT",path,editBody(f.draft()),version("sales_order",f.draft())),update,"PUT",path);
            int delete=!p.active()?401:i==0&&p.has("orders.delete.own")?204:403;
            expect(send(c,"DELETE",path,null,version("sales_order",f.draft())),delete,"DELETE",path);if(delete==204)allOrders.remove(f.draft());
            path="/api/v1/orders/"+f.issueDraft()+"/invoice";int issued=!p.active()?401:p.has("invoices.issue.all")||(i==0&&p.has("invoices.issue.own"))?201:403;
            expect(send(c,"POST",path,null,null),issued,"POST",path);
        }
        path="/api/v1/orders/"+b.issueDraft()+"/payment";expect(send(c,"POST",path,Map.of("amount","1.00"),null),permit(p,"payments.confirm",200),"POST",path);
        UUID freeLine=a.lines().get(3);path="/api/v1/tasks";UUID upload=stage(p.active()?users.get(p.id()):anchor);
        response=send(c,"POST",path,taskBody(a.paid(),freeLine,upload,null),null);expect(response,permit(p,"tasks.create",201),"POST",path);if(response.statusCode()==201)allTasks.add(id(response));
        for(int i=0;i<2;i++){
            Fixture f=i==0?a:b;UUID task=f.taskIds().getFirst();path="/api/v1/tasks/"+task;
            expect(send(c,"PUT",path,taskBody(f.paid(),f.lines().getFirst(),null,f.taskFiles().getFirst()),version("production_task",task)),!p.active()?401:i==0&&p.has("tasks.update.own")?200:403,"PUT",path);
            int deleted=!p.active()?401:i==0&&p.has("tasks.delete.own")?204:403;expect(send(c,"DELETE",path,null,version("production_task",task)),deleted,"DELETE",path);if(deleted==204)allTasks.remove(task);
        }
        // A technician may claim another creator's CREATED task. Completion/failure remain assignee-bound.
        UUID started=b.taskIds().get(2);path="/api/v1/tasks/"+started+"/start";expect(send(c,"POST",path,null,null),permit(p,"tasks.start",200),"POST",path);
        if(p.active()&&p.has("tasks.start")){
            assertEquals(users.get(p.id()),jdbc.queryForObject("SELECT assigned_technician_id FROM production_task WHERE id=?",UUID.class,started));
            path="/api/v1/tasks/"+started+"/complete";expect(send(c,"POST",path,null,null),permit(p,"tasks.complete.assigned",200),"POST",path);
            UUID failed=a.taskIds().get(2);path="/api/v1/tasks/"+failed+"/start";expect(send(c,"POST",path,null,null),200,"POST",path);
            path="/api/v1/tasks/"+failed+"/fail";expect(send(c,"POST",path,Map.of("failureReason","سبب اختبار معزول"),null),permit(p,"tasks.fail.assigned",200),"POST",path);
        }else{
            path="/api/v1/tasks/"+a.taskIds().get(1)+"/complete";expect(send(c,"POST",path,null,null),!p.active()?401:403,"POST",path);
            path="/api/v1/tasks/"+a.taskIds().get(1)+"/fail";expect(send(c,"POST",path,Map.of("failureReason","سبب اختبار"),null),!p.active()?401:403,"POST",path);
        }
        for(String command:List.of("complete","fail")){path="/api/v1/tasks/"+b.taskIds().get(1)+"/"+command;expect(send(c,"POST",path,command.equals("fail")?Map.of("failureReason","سبب اختبار"):null,null),!p.active()?401:403,"POST",path);}
        for(var guarded:Map.of("users.manage","/api/v1/admin/users","roles.manage","/api/v1/admin/roles","operations.read","/api/v1/admin/operations","orders.review","/api/v1/order-reviews","complaints.read","/api/v1/complaints").entrySet()){
            path=guarded.getValue();expect(get(c,path),!p.active()?401:p.protectedGrant(guarded.getKey())?200:403,"GET",path);
        }
        path="/api/v1/admin/company";expect(get(c,path),permit(p,"settings.manage",200),"GET",path);
        path="/api/v1/admin/catalog/items";response=send(c,"POST",path,Map.of("nameAr","صنف مفوض معزول","categoryId",UUID.fromString("00000000-0000-4000-8000-000000000001"),"kind","PRODUCT","unit","قطعة","grossPrice","115.00","active",true),null);expect(response,permit(p,"catalog.manage",201),"POST",path);
        if(response.statusCode()==201){UUID created=id(response);expect(send(c,"DELETE",path+"/"+created,null,version("catalog_item",created)),204,"DELETE",path+"/"+created);}
        path="/api/v1/orders/"+a.paid()+"/refund";expect(send(c,"POST",path,Map.of("note","اختبار مصفوفة"),null),!p.active()?401:p.protectedGrant("refunds.confirm")?200:403,"POST",path);
        path="/api/v1/complaints/"+a.complaint()+"/decision";expect(send(c,"POST",path,Map.of("status","ACCEPTED","reply","رد قرار معزول","version",0),null),!p.active()?401:p.protectedGrant("complaints.read")?200:403,"POST",path);
        path="/api/v1/complaints";response=send(c,"POST",path,Map.of("anonymous",false,"typeCode","OTHER","title","شكوى مصفوفة","body","محتوى معزول","uploadIds",List.of()),null);expect(response,p.active()?201:401,"POST",path);if(response.statusCode()==201)allComplaints.add(id(response));
        covered.addAll(Set.of("orders.create","orders.update.own","orders.delete.own","invoices.issue.own","invoices.issue.all","payments.confirm","refunds.confirm","tasks.create","tasks.update.own","tasks.delete.own","tasks.start","tasks.complete.assigned","tasks.fail.assigned","users.manage","roles.manage","operations.read","orders.review","complaints.read","catalog.manage","settings.manage"));
        save("commands-"+p.id(),Map.of("principal",p.id(),"ownAndForeignMutationCells",true,"foreignTaskClaimPermittedOnlyByStartGrant",true,"otherAssigneeCompletionAndFailureDenied",true,"protectedMembershipAndGrant",p.protectedManager()));
    }

    @Order(3) @ParameterizedTest(name="{0}") @MethodSource("principals")
    void separatelyDelegatedReportReadAndExport(Principal p)throws Exception {
        HttpClient c=clients.get(p.id());
        for(String family:List.of("order-register","current-financial-position","payment-refund-activity","sales-by-employee","products-services","internal-vat","task-overview","technician-activity")){
            String path="/api/v1/reports/"+family+(family.equals("internal-vat")?"?dateBasis=issue":"");expect(get(c,path),permit(p,"reports.read",200),"GET",path);
        }
        if(p.active()&&p.has("reports.read"))assertEquals(allOrders,pagedIds(c,"/api/v1/reports/order-register","rows"),"Delegated reports include independently tracked foreign records, regardless of ordinary scope");
        String path="/api/v1/report-jobs";var response=send(c,"POST",path,Map.of("type","order-register","filters",Map.of()),null);expect(response,permit(p,"reports.export",202),"POST",path);
        if(response.statusCode()==202){UUID job=id(response);jobs.put(p.id(),job);assertEquals(allOrders.size(),jdbc.queryForObject("SELECT row_count FROM report_job_dataset WHERE job_id=?",Integer.class,job));ready(job);path+="/"+job;expect(get(c,path),200,"GET",path);var download=get(c,path+"/download");expect(download,200,"GET",path+"/download");assertEquals(sha(pdf),sha(download.body()));}
        covered.addAll(Set.of("reports.read","reports.export"));save("reports-"+p.id(),Map.of("principal",p.id(),"readGrant",p.has("reports.read"),"exportGrant",p.has("reports.export"),"eightFamilies",true,"ordinaryScopeIndependent",true,"exportArtifactCacheFixtureOnly",true,"actualReportDatasetMaterialized",p.active()&&p.has("reports.export")));
    }

    @Order(4) @Test void exportRequesterAndSessionReauthorization()throws Exception {
        UUID job=jobs.get("reports_read_export");assertNotNull(job);String path="/api/v1/report-jobs/"+job;
        for(Principal p:matrix)if(!p.id().equals("reports_read_export")){
            int status=!p.active()?401:p.has("reports.export")?404:403;expect(get(clients.get(p.id()),path),status,"GET",path);expect(get(clients.get(p.id()),path+"/download"),status,"GET",path+"/download");
        }
        HttpClient manager=clients.get("manager_a"),old=clients.get("custom_own");UUID user=users.get("custom_own");
        expect(send(manager,"PATCH","/api/v1/admin/users/"+user,Map.of("roleIds",List.of(roles.get("CUSTOM_OWN"),roles.get("CUSTOM_ALL"))),version("app_user",user)),200,"PATCH","assign-all");expect(get(old,"/api/v1/auth/me"),401,"GET","revoked-old-session");
        HttpClient changed=login("custom_own",200);expect(get(changed,"/api/v1/orders/"+foreign.get("custom_own").draft()),200,"GET","foreign-after-legitimate-role-addition");
        expect(send(manager,"PATCH","/api/v1/admin/users/"+user,Map.of("roleIds",List.of(roles.get("CUSTOM_OWN"))),version("app_user",user)),200,"PATCH","restore-own");expect(get(changed,"/api/v1/auth/me"),401,"GET","revoked-all-session");changed=login("custom_own",200);expect(get(changed,"/api/v1/orders/"+foreign.get("custom_own").draft()),404,"GET","foreign-after-role-removal");expect(get(changed,"/api/v1/reports/order-register"),403,"GET","report-not-unlocked-by-role-union");
        UUID owner=users.get("reports_read_export");old=clients.get("reports_read_export");
        expect(send(manager,"PATCH","/api/v1/admin/users/"+owner,Map.of("roleIds",List.of(roles.get("REPORT_READ"))),version("app_user",owner)),200,"PATCH","revoke-export");expect(get(old,path+"/download"),401,"GET","old-export-session");
        changed=login("reports_read_export",200);expect(get(changed,"/api/v1/reports/order-register"),200,"GET","retained-report-read");expect(get(changed,path+"/download"),403,"GET","owner-without-export-grant");
        expect(send(manager,"PATCH","/api/v1/admin/users/"+owner,Map.of("roleIds",List.of(roles.get("REPORT_BOTH"))),version("app_user",owner)),200,"PATCH","restore-export");changed=login("reports_read_export",200);expect(get(changed,path+"/download"),200,"GET","restored-export-owner");
        expect(send(manager,"PATCH","/api/v1/admin/users/"+owner,Map.of("active",false),version("app_user",owner)),200,"PATCH","deactivate-export-owner");expect(get(changed,path+"/download"),401,"GET","inactive-export-owner");login("reports_read_export",401);
        save("reauthorization",Map.of("exportRequesterScopedEvenForOtherManagers",true,"legitimateRoleUnionAndRemoval",true,"oldSessionsRevoked",true,"exportReadIndependentAfterRevocation",true,"inactiveLoginAndExistingSessionDenied",true));
    }

    @Order(5) @Test void anonymousAndCsrfBoundaries()throws Exception {
        HttpClient anonymous=client();for(String path:List.of("/api/v1/orders","/api/v1/tasks","/api/v1/complaints/mine","/api/v1/admin/users","/api/v1/reports/order-register","/api/v1/report-jobs/"+jobs.get("manager_a")+"/download"))expect(get(anonymous,path),401,"GET",path);
        String path="/api/v1/orders";expect(send(anonymous,"POST",path,orderBody(),null),401,"POST",path);
        HttpClient employee=clients.get("employee");var response=employee.send(HttpRequest.newBuilder(URI.create(base()+path)).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(orderBody()))).build(),HttpResponse.BodyHandlers.ofByteArray());expect(response,403,"POST","missing-csrf");
        save("anonymous-csrf",Map.of("authenticatedApis401",true,"validCookieWithoutCsrf403",true));
    }
    @Order(6) @Test void matrixCoverageAndMultipleManagers()throws Exception {
        assertEquals(ImplementedPermissions.KEYS,covered);assertEquals(72,Files.list(evidence).filter(p->p.getFileName().toString().matches("(scopes|commands|reports)-.*-case.json")).count());
        for(String name:List.of("manager_a","manager_b")){Principal p=matrix.stream().filter(row->row.id().equals(name)).findFirst().orElseThrow();identity(clients.get(name),p);expect(get(clients.get(name),"/api/v1/admin/users"),200,"GET","two-manager-access-"+name);}
        assertTrue(jdbc.queryForObject("SELECT count(DISTINCT u.id) FROM app_user u JOIN user_role ur ON ur.user_id=u.id JOIN app_role r ON r.id=ur.role_id WHERE u.active AND NOT u.must_change_password AND r.code='SYSTEM_MANAGER' AND r.protected",Integer.class)>=2);
        save("coverage",Map.of("principals",24,"parameterizedCases",72,"extraCases",3,"recognizedPermissionKeys",new TreeSet<>(covered),"twoValidProtectedManagersRemain",true,"h2Substitution",false,"browserVisibilityUsedAsProof",false));
    }

    private Fixture fixture(UUID owner,boolean assigned)throws Exception {
        actor(owner);UUID draft=draft(),issueDraft=draft(),paid=draft(4);invoices.issue(paid,UUID.randomUUID().toString());actor(anchor);payments.confirm(paid,money("460.00"),UUID.randomUUID().toString());actor(owner);
        List<UUID> lines=jdbc.query("SELECT id FROM order_line WHERE order_id=? ORDER BY position",(r,i)->r.getObject(1,UUID.class),paid);List<UUID> ids=new ArrayList<>(),files=new ArrayList<>();
        for(int i=0;i<3;i++){UUID upload=stage(owner);actor(owner);UUID id=tasks.create(new TaskDraftService.Draft("مهمة مصفوفة","محتوى معزول",null,List.of(),List.of(new TaskAttachmentService.Selection(upload,null,AttachmentKind.DESIGN,1,lines.get(i))),paid,List.of(lines.get(i)),24),UUID.randomUUID().toString()).resourceId();ids.add(id);allTasks.add(id);files.add(jdbc.queryForObject("SELECT file_id FROM task_attachment WHERE task_id=?",UUID.class,id));}
        if(assigned){actor(anchor);execution.start(ids.get(1),UUID.randomUUID().toString());}
        actor(owner);UUID upload=stage(owner);actor(owner);UUID complaint=complaints.create(new ComplaintService.CreateRequest(false,"OTHER","شكوى خاصة","تفاصيل خاصة",List.of(upload))).id();allComplaints.add(complaint);
        UUID complaintFile=jdbc.queryForObject("SELECT file_id FROM complaint_attachment WHERE complaint_id=?",UUID.class,complaint),invoice=jdbc.queryForObject("SELECT id FROM invoice WHERE order_id=?",UUID.class,paid),receipt=jdbc.queryForObject("SELECT id FROM receipt WHERE order_id=?",UUID.class,paid);
        for(String table:List.of("invoice","receipt"))jdbc.update("UPDATE "+table+" SET pdf_bytes=?,pdf_sha256=?,render_state='READY',render_attempts=1,rendered_at=clock_timestamp() WHERE order_id=?",pdf,sha(pdf),paid);
        return new Fixture(draft,issueDraft,paid,lines,ids,files,complaint,complaintFile,invoice,receipt);
    }
    private UUID draft(){return draft(1);}
    private UUID draft(int count){var lines=new ArrayList<OrderItemRequestDto>();for(int i=0;i<count;i++)lines.add(new OrderItemRequestDto(item,0L,new QuantityAmount(new BigDecimal("1.000")),null,null));UUID id=orders.create(new OrderCreateRequestDto("عميل مصفوفة","0512345678",null,null,"CATALOG",0,lines),UUID.randomUUID().toString()).resourceId();allOrders.add(id);return id;}
    private UUID stage(UUID user)throws Exception {actor(user);try{return uploads.stage(new MockMultipartFile("file","matrix.pdf","application/pdf",pdf)).uploadId();}finally{SecurityContextHolder.clearContext();}}
    private UUID user(String name,List<String> codes){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES (?,?,?,'مستخدم مصفوفة',?,false)",id,prefix+name,prefix+name,passwords.hash(password.toCharArray()));for(String code:codes)jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",UUID.randomUUID(),id,roles.get(code));return id;}
    private void actor(UUID user){long version=jdbc.queryForObject("SELECT auth_version FROM app_user WHERE id=?",Long.class,user);SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(new SessionActor(user,version),null,List.of()));}
    private MoneyAmount money(String value){return new MoneyAmount(new BigDecimal(value));}
    private Map<String,Object> orderBody(){return Map.of("customerName","عميل مصفوفة","customerPhone","0512345678","pricingMode","CATALOG","discountPercent",0,"items",List.of(Map.of("catalogItemId",item,"catalogVersion",0,"quantity","1.000")));}
    private Map<String,Object> editBody(UUID order){UUID line=jdbc.queryForObject("SELECT id FROM order_line WHERE order_id=? ORDER BY position LIMIT 1",UUID.class,order);return Map.of("customerName","عميل معدل","customerPhone","0512345678","pricingMode","CATALOG","discountPercent",0,"items",List.of(Map.of("savedLineId",line,"catalogItemId",item,"quantity","1.000","refreshCatalog",false)));}
    private Map<String,Object> taskBody(UUID order,UUID line,UUID upload,UUID retained){var attachment=new LinkedHashMap<String,Object>();attachment.put(upload==null?"retainedFileId":"uploadId",upload==null?retained:upload);attachment.put("kind","DESIGN");attachment.put("position",1);attachment.put("orderLineId",line);return Map.of("title","مهمة مصفوفة معدلة","description","تفاصيل","attachments",List.of(attachment),"orderId",order,"orderLineIds",List.of(line),"deliveryHours",24);}
    private int permit(Principal p,String key,int positive){return !p.active()?401:p.has(key)?positive:403;}
    private int scopeStatus(Principal p,String scope,boolean own){return !p.active()?401:scope.equals("NONE")?403:scope.equals("ALL")||own?200:404;}
    private void readFamily(HttpClient c,Principal p,String family,String scope,UUID ownId,UUID foreignId,Set<UUID> ownIds,Set<UUID> allIds)throws Exception {String path="/api/v1/"+family;expect(get(c,path),!p.active()?401:scope.equals("NONE")?403:200,"GET",path);if(p.active()&&!scope.equals("NONE"))assertEquals(scope.equals("ALL")?allIds:ownIds,pagedIds(c,path,"items"));expect(get(c,path+"/"+ownId),scopeStatus(p,scope,true),"GET",path+"/own");expect(get(c,path+"/"+foreignId),scopeStatus(p,scope,false),"GET",path+"/foreign");expect(get(c,path+"/"+UUID.randomUUID()),!p.active()?401:scope.equals("NONE")?403:404,"GET",path+"/absent");}
    private Set<UUID> pagedIds(HttpClient c,String path,String field)throws Exception {Set<UUID> found=new LinkedHashSet<>();int page=0;long total;do{String url=path+(path.contains("?")?"&":"?")+"size=100&page="+page++;var response=get(c,url);expect(response,200,"GET",url);Map<String,Object> body=object(response.body());total=((Number)body.get("totalElements")).longValue();Set<UUID> ids=ids(body,field);assertFalse(ids.isEmpty()&&found.size()<total,"Pagination made no progress");for(UUID id:ids)assertTrue(found.add(id),"Duplicate across pages");}while(found.size()<total);assertEquals(total,found.size());return found;}
    private Set<UUID> ids(Map<String,Object> body,String key){Set<UUID> result=new LinkedHashSet<>();for(var row:maps(body,key))assertTrue(result.add(UUID.fromString(row.get("id").toString())));return result;}
    @SuppressWarnings("unchecked") private List<Map<String,Object>> maps(Map<String,Object> body,String key){return (List<Map<String,Object>>)body.get(key);}
    private void ready(UUID job)throws Exception {UUID key=UUID.randomUUID();Files.write(artifacts.resolve("rowad-report-"+key+".pdf"),pdf);jdbc.update("UPDATE report_job SET state='READY',progress_pct=100,attempts=1,result_storage_key=?,result_sha256=?,result_byte_size=?,result_part_count=1,result_media_type='application/pdf',completed_at=now(),expires_at=now()+interval '24 hours',next_attempt_at=NULL,claim_token=NULL,lease_expires_at=NULL,worker_id=NULL,updated_at=now(),version=version+1 WHERE id=?",key,sha(pdf),pdf.length,job);}
    private void identity(HttpClient client,Principal p)throws Exception {var response=get(client,"/api/v1/auth/me");assertStatus(response,200);var me=object(response.body());assertEquals(p.protectedManager(),me.get("protectedManager"));assertEquals(p.expectedPermissions(),new TreeSet<>((Collection<String>)me.get("permissions")));}
    private long version(String table,UUID id){return jdbc.queryForObject("SELECT version FROM "+table+" WHERE id=?",Long.class,id);}
    private UUID id(HttpResponse<byte[]> response){return UUID.fromString(object(response.body()).get("id").toString());}
    private String sha(byte[] bytes)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
    private String base(){return "https://127.0.0.1:"+port;}
    private HttpClient client()throws Exception {KeyStore trust=KeyStore.getInstance("PKCS12");try(var input=Files.newInputStream(keyStore)){trust.load(input,TLS_PASSWORD.toCharArray());}var factory=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());factory.init(trust);SSLContext tls=SSLContext.getInstance("TLS");tls.init(null,factory.getTrustManagers(),null);return HttpClient.newBuilder().sslContext(tls).cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(10)).build();}
    private HttpClient login(String name,int status)throws Exception {HttpClient c=client();var response=send(c,"POST","/api/v1/auth/login",Map.of("username",prefix+name,"password",password),null);assertStatus(response,status);return c;}
    private HttpResponse<byte[]> send(HttpClient c,String method,String path,Map<String,?> body,Long version)throws Exception {var csrf=get(c,"/api/v1/auth/csrf");assertStatus(csrf,200);var token=object(csrf.body());var request=HttpRequest.newBuilder(URI.create(base()+path)).timeout(Duration.ofSeconds(45)).header(token.get("headerName").toString(),token.get("token").toString()).header("Origin",base()).header("Idempotency-Key",UUID.randomUUID().toString()).header("Content-Type","application/json");if(version!=null)request.header("If-Match","\""+version+"\"");return c.send(request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build(),HttpResponse.BodyHandlers.ofByteArray());}
    private HttpResponse<byte[]> get(HttpClient c,String path)throws Exception {return c.send(HttpRequest.newBuilder(URI.create(base()+path)).timeout(Duration.ofSeconds(30)).GET().build(),HttpResponse.BodyHandlers.ofByteArray());}
    @SuppressWarnings("unchecked") private Map<String,Object> object(byte[] bytes){return json.readValue(bytes,Map.class);}
    private void assertStatus(HttpResponse<byte[]> response,int status){assertEquals(status,response.statusCode(),()->new String(response.body(),java.nio.charset.StandardCharsets.UTF_8));}
    private void expect(HttpResponse<byte[]> response,int expected,String method,String path){requests.add(Map.of("method",method,"path",path,"expectedStatus",expected,"actualStatus",response.statusCode(),"actualUriPath",response.request().uri().getRawPath(),"actualQuery",Objects.toString(response.request().uri().getRawQuery(),"")));assertStatus(response,expected);}
    private void save(String name,Map<String,Object> facts)throws Exception {var value=new LinkedHashMap<String,Object>(facts);value.put("instruction",41);value.put("state","PASS");value.put("runId",System.getenv("ROWAD_PERMISSION_MATRIX_RUN_ID"));value.put("requests",new ArrayList<>(requests.subList(caseStart,requests.size())));value.put("productionTouched",false);Files.writeString(evidence.resolve(name+"-case.json"),json.writeValueAsString(value));}
}

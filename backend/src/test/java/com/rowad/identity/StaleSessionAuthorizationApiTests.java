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
import org.junit.jupiter.params.provider.ValueSource;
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
@EnabledIfEnvironmentVariable(named="ROWAD_STALE_SESSION_RUN_ID",matches="[a-f0-9]{32}")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class StaleSessionAuthorizationApiTests {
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
        root=Path.of(System.getenv("ROWAD_STALE_SESSION_ROOT")).toRealPath();
        assertEquals(Path.of("C:/RowadBuildCache/disposable/stale-session-authorization").toRealPath(),root.getParent());
        assertEquals(root.resolve("cluster"),Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath());
        assertEquals(System.getenv("ROWAD_STALE_SESSION_RUN_ID"),Files.readString(root.resolve("ROWAD_FRESH_MIGRATION.marker")).trim());
        keyStore=root.resolve("loopback.p12").toRealPath();
        artifacts=Files.createDirectory(root.resolve("report-artifacts"));
        evidence=Files.createDirectory(Path.of(System.getenv("ROWAD_TEST_EVIDENCE_DIR")).resolve("stale-session-authorization"));
        properties.add("server.ssl.enabled",()->true);
        properties.add("server.ssl.key-store",()->keyStore.toUri().toString());
        properties.add("server.ssl.key-store-type",()->"PKCS12");
        properties.add("server.ssl.key-store-password",()->TLS_PASSWORD);
        properties.add("ROWAD_RENDERER_JAR",()->"");
        properties.add("ROWAD_REPORT_TEMP_ROOT",()->artifacts.toString());
        properties.add("rowad.backup.command-root",()->root.resolve("commands").toString());
        for(String key:List.of("rowad.backup.command-status-manifest","rowad.backup.status-manifest","rowad.host.status-manifest","rowad.backup.disk-status-manifest"))properties.add(key,()->"");
    }

    private final Map<HttpClient,Map<String,Object>> tokens=new IdentityHashMap<>();
    private final Set<String> sensitive=new HashSet<>();
    record Subject(String name,UUID id,UUID role,Fixture fixture) {}
    record Keyed(String operation,String path,Map<String,?> body,String key,int status) {}
    @BeforeAll void fixtures()throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM app_user",Integer.class));
        prefix="s44_"+UUID.randomUUID().toString().replace("-","").substring(0,12)+"_";
        password="Aa1!"+UUID.randomUUID();sensitive.add(password);
        try(var document=new PDDocument();var bytes=new ByteArrayOutputStream()){document.addPage(new PDPage());document.save(bytes);pdf=bytes.toByteArray();}
        for(String code:List.of("EMPLOYEE","CASHIER","TECHNICIAN","SYSTEM_MANAGER"))roles.put(code,jdbc.queryForObject("SELECT id FROM app_role WHERE code=?",UUID.class,code));
        users.put("manager_a",user("manager_a",List.of("SYSTEM_MANAGER")));users.put("manager_b",user("manager_b",List.of("SYSTEM_MANAGER")));
        anchor=user("anchor",List.of("EMPLOYEE","CASHIER","TECHNICIAN"));
        item=UUID.randomUUID();jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES (?,'صنف جلسة معزولة',?,'PRODUCT','قطعة',115.00,true)",item,UUID.fromString("00000000-0000-4000-8000-000000000001"));
        clients.put("manager_a",login("manager_a",200));clients.put("manager_b",login("manager_b",200));
        foreign.put("anchor",fixture(anchor,false));SecurityContextHolder.clearContext();
        assertEquals(2,usableManagers());
        Files.writeString(evidence.resolve("fixture-facts.json"),json.writeValueAsString(Map.of("instruction",44,"twoInitialProtectedManagers",2,"postgresql",true,"syntheticPdfCachesOnly",true,"rendererQualification",false,"productionTouched",false)));
    }
    @BeforeEach void begin(){DisposableDatabaseGuard.verifyEnvironmentAndServer();jdbc.update("DELETE FROM login_throttle");caseStart=requests.size();}
    @AfterEach void clear(){SecurityContextHolder.clearContext();}
    @AfterAll void evidenceContainsNoCredentials()throws Exception {try(var files=Files.list(evidence)){for(Path path:files.filter(Files::isRegularFile).toList())for(String value:sensitive)assertFalse(Files.readString(path).contains(value),"Fixture secret in evidence");}}

    @Order(1) @ParameterizedTest @ValueSource(strings={"orders.create","invoices.issue","payments.confirm","refunds.confirm","tasks.create","tasks.start","tasks.complete","tasks.fail","reports.export"})
    void everyKeyedOperationRechecksRemovedGrant(String operation)throws Exception {
        List<String> grants=switch(operation){case "invoices.issue"->List.of("invoices.issue.all");case "tasks.start","tasks.complete","tasks.fail"->List.of("tasks.start","tasks.complete.assigned","tasks.fail.assigned");default->List.of(operation);};
        Subject u;
        if(operation.equals("refunds.confirm")) {
            UUID owner=users.get("manager_b"),temporary=UUID.randomUUID();jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",temporary,owner,roles.get("EMPLOYEE"));Fixture f=fixture(owner,false);jdbc.update("DELETE FROM user_role WHERE id=?",temporary);u=new Subject("manager_b",owner,roles.get("SYSTEM_MANAGER"),f);
            grants=roleGrants(u.role());
        }else u=subject("replay_"+operation.replace('.','_'),grants);
        HttpClient old=login(u.name(),200),second=login(u.name(),200);Keyed command=command(operation,u);var original=keySend(old,command,false);expect(original,command.status(),"POST",command.path());
        String saved=sha(original.body()),before=fingerprint();assertCompleted(u,command);
        expect(keySend(old,command,false),command.status(),"POST",command.path());assertEquals(saved,sha(keySend(second,command,false).body()));assertEquals(before,fingerprint());
        List<String> remaining=new ArrayList<>(grants);String removed=switch(operation){case "invoices.issue"->"invoices.issue.all";case "tasks.complete"->"tasks.complete.assigned";case "tasks.fail"->"tasks.fail.assigned";default->operation;};remaining.remove(removed);
        editRole(u.role(),remaining);if(operation.equals("refunds.confirm"))clients.put("manager_a",login("manager_a",200));
        expect(keySend(old,command,true),401,"POST",command.path());expect(get(second,"/api/v1/auth/me"),401,"GET","second-session-revoked");
        HttpClient fresh=login(u.name(),200);expect(keySend(fresh,command,false),403,"POST",command.path());assertEquals(before,fingerprint());assertCompleted(u,command);
        editRole(u.role(),grants);if(operation.equals("refunds.confirm"))clients.put("manager_a",login("manager_a",200));
        expect(get(fresh,"/api/v1/auth/me"),401,"GET","grant-restoration-revokes-session");fresh=login(u.name(),200);var replay=keySend(fresh,command,false);expect(replay,command.status(),"POST",command.path());assertEquals(saved,sha(replay.body()));assertEquals(before,fingerprint());
        if(operation.equals("tasks.start"))expect(send(fresh,"POST",command.path().replace("/start","/complete"),null,null),200,"POST","finish-owned-fixture-task");
        covered.add(operation);save("replay-"+operation,Map.of("operation",operation,"exactKeyAndBody",true,"keySha256",sha(command.key().getBytes(java.nio.charset.StandardCharsets.UTF_8)),"savedResponseSha256",saved,"twoOldSessionsRevoked",true,"freshGrantlessReplay403",true,"restoredGrantReplayIdentical",true,"businessFingerprintUnchanged",true));
    }

    @Order(2) @ParameterizedTest @ValueSource(strings={"permission-removal","account-disablement","password-reset","role-change"})
    void staleDownloadsAndReplayAfterEveryRevocationChannel(String change)throws Exception {
        List<String> grants=List.of("orders.create","documents.print.all","tasks.read.all","reports.read","reports.export");Subject u=subject("downloads_"+change.replace('-','_'),grants);
        HttpClient original=login(u.name(),200);Keyed command=command("orders.create",u);var result=keySend(original,command,false);expect(result,201,"POST",command.path());String saved=sha(result.body());
        var exported=send(original,"POST","/api/v1/report-jobs",Map.of("type","order-register","filters",Map.of()),null);expect(exported,202,"POST","/api/v1/report-jobs");UUID job=id(exported);ready(job);
        List<String> paths=downloadPaths(u.fixture(),job);List<HttpClient> stale=new ArrayList<>();
        for(String path:paths){HttpClient c=login(u.name(),200);stale.add(c);var response=get(c,path);expect(response,200,"GET",path);if(path.contains("/invoices/")||path.contains("/receipts/")){assertEquals("application/pdf",response.headers().firstValue("content-type").orElse(""));try(var printed=org.apache.pdfbox.Loader.loadPDF(response.body())){assertEquals(1,printed.getNumberOfPages());assertTrue(printed.getPage(0).getResources().getXObjectNames().iterator().hasNext(),"Current payment-status print badge expected");}assertNotEquals(sha(pdf),sha(response.body()),"Print copy is stamped; retained fixture PDF is separate");}else if(!path.contains("reports/"))assertEquals(sha(pdf),sha(response.body()),path);}
        HttpClient replaySession=login(u.name(),200);cacheToken(replaySession);String before=fingerprint();String replacement=null;
        switch(change){
            case "permission-removal"->editRole(u.role(),List.of());
            case "account-disablement"->patch(u.id(),Map.of("active",false));
            case "role-change"->{UUID none=createRole(List.of());patch(u.id(),Map.of("roleIds",List.of(none)));}
            case "password-reset"->{var response=send(clients.get("manager_a"),"POST","/api/v1/admin/users/"+u.id()+"/reset-password",Map.of(),null);expect(response,200,"POST","password-reset");replacement=secret(object(response.body()).get("temporaryPassword"));}
        }
        for(int i=0;i<paths.size();i++)expect(get(stale.get(i),paths.get(i)),401,"GET",paths.get(i));expect(keySend(replaySession,command,true),401,"POST",command.path());assertEquals(before,fingerprint());
        if(change.equals("account-disablement")){login(u.name(),401);var response=patch(u.id(),Map.of("active",true));replacement=secret(object(response.body()).get("temporaryPassword"));}
        if(replacement!=null){loginWith(u.name(),password,401);HttpClient forced=loginWith(u.name(),replacement,200);for(String path:paths)expect(get(forced,path),403,"GET",path);expect(keySend(forced,command,false),403,"POST",command.path());String permanent=secret("Aa1!"+UUID.randomUUID());expect(send(forced,"POST","/api/v1/auth/change-password",Map.of("currentPassword",replacement,"newPassword",permanent),null),204,"POST","first-change");expect(get(forced,"/api/v1/auth/me"),401,"GET","changed-credential-session");HttpClient fresh=loginWith(u.name(),permanent,200);for(String path:paths)expect(get(fresh,path),200,"GET",path);var replay=keySend(fresh,command,false);expect(replay,201,"POST",command.path());assertEquals(saved,sha(replay.body()));}
        else {HttpClient fresh=login(u.name(),200);for(String path:paths)expect(get(fresh,path),path.contains("/complaints/")?200:403,"GET",path);expect(keySend(fresh,command,false),403,"POST",command.path());}
        assertEquals(before,fingerprint());assertCompleted(u,command);save("downloads-"+change,Map.of("revocationChannel",change,"independentAuthenticatedSessionPerDownload",true,"staleDownloadsAndExactReplay401",true,"freshAccessUsesCurrentGrants",true,"complaintOwnerAccessIsIdentityBound",true,"noDuplicateBusinessEffects",true));
    }

    @Order(3) @Test void scopeDowngradeReauthorizesExistingDocumentFileAndReportArtifacts()throws Exception {
        Subject u=subject("scope",List.of("documents.print.all","tasks.read.all","orders.read.all","reports.read","reports.export"));HttpClient old=login(u.name(),200);Fixture a=u.fixture(),b=foreign.get("anchor");
        var exported=send(old,"POST","/api/v1/report-jobs",Map.of("type","order-register","filters",Map.of()),null);expect(exported,202,"POST","export-before-scope-change");UUID job=id(exported);ready(job);
        for(String path:documentAndTaskPaths(b))expect(get(old,path),200,"GET",path);
        editRole(u.role(),List.of("documents.print.own","tasks.read.own","orders.read.own","reports.read"));expect(get(old,"/api/v1/report-jobs/"+job+"/download"),401,"GET","old-artifact-session");HttpClient fresh=login(u.name(),200);
        String before=fingerprint();for(String path:documentAndTaskPaths(a))expect(get(fresh,path),200,"GET",path);for(String path:documentAndTaskPaths(b))expect(get(fresh,path),404,"GET",path);
        expect(get(fresh,"/api/v1/complaints/"+a.complaint()+"/files/"+a.complaintFile()),200,"GET","own-complaint-file");expect(get(fresh,"/api/v1/complaints/"+b.complaint()+"/files/"+b.complaintFile()),404,"GET","foreign-complaint-file");
        expect(get(fresh,"/api/v1/reports/order-register"),200,"GET","delegated-report-retained");for(String suffix:List.of("","/download"))expect(get(fresh,"/api/v1/report-jobs/"+job+suffix),403,"GET","export-grant-removed");assertEquals(before,fingerprint());
        save("scope-downloads",Map.of("allToOwn",true,"ownBinariesRemainAccessible",true,"foreignDocumentsAndTaskFiles404",true,"complaintOwnership404",true,"reportReadDoesNotGrantExport",true,"existingArtifactReauthorized",true));
    }
    @Order(4) @Test void invoiceReplayRechecksForeignOwnershipWhenAllGrantBecomesOwn()throws Exception {
        Subject u=subject("invoice_scope",List.of("invoices.issue.all"));Fixture f=foreign.get("anchor");Keyed c=new Keyed("invoices.issue","/api/v1/orders/"+f.issueDraft()+"/invoice",null,UUID.randomUUID().toString(),201);HttpClient old=login(u.name(),200);var original=keySend(old,c,false);expect(original,201,"POST",c.path());String before=fingerprint(),saved=sha(original.body());editRole(u.role(),List.of("invoices.issue.own"));expect(keySend(old,c,true),401,"POST",c.path());HttpClient fresh=login(u.name(),200);expect(keySend(fresh,c,false),403,"POST",c.path());assertEquals(before,fingerprint());assertCompleted(u,c);
        editRole(u.role(),List.of("invoices.issue.all"));var replay=keySend(login(u.name(),200),c,false);expect(replay,201,"POST",c.path());assertEquals(saved,sha(replay.body()));assertEquals(before,fingerprint());save("invoice-scope-replay",Map.of("allGrantRemovedOwnGrantRetained",true,"foreignCreatorReplayDenied",true,"restoredAllGrantReturnsSameStoredResponse",true,"noDuplicateInvoice",true));
    }
    @Order(5) @Test void refundReplayRechecksProtectedManagerMembership()throws Exception {
        HttpClient old=login("manager_b",200);Fixture f=foreign.get("anchor");Keyed c=new Keyed("refunds.confirm","/api/v1/orders/"+f.paid()+"/refund",Map.of("note","استرداد اختبار جلسة"),UUID.randomUUID().toString(),200);var original=keySend(old,c,false);expect(original,200,"POST",c.path());String before=fingerprint(),saved=sha(original.body());patch(users.get("manager_b"),Map.of("roleIds",List.of(roles.get("EMPLOYEE"))));expect(keySend(old,c,true),401,"POST",c.path());HttpClient fresh=login("manager_b",200);assertEquals(false,object(get(fresh,"/api/v1/auth/me").body()).get("protectedManager"));expect(keySend(fresh,c,false),403,"POST",c.path());assertEquals(1,usableManagers());assertEquals(before,fingerprint());patch(users.get("manager_b"),Map.of("roleIds",List.of(roles.get("SYSTEM_MANAGER"))));fresh=login("manager_b",200);var replay=keySend(fresh,c,false);expect(replay,200,"POST",c.path());assertEquals(saved,sha(replay.body()));assertEquals(before,fingerprint());assertEquals(2,usableManagers());save("refund-membership-replay",Map.of("protectedMembershipRechecked",true,"legitimateTwoToOneToTwoManagers",true,"remainingManagerUsable",true,"storedRefundUnchanged",true));
    }
    @Order(6) @Test void multipleManagersAndLastUsableManagerChangesStayRecoverable()throws Exception {
        assertEquals(Set.of("orders.create","invoices.issue","payments.confirm","refunds.confirm","tasks.create","tasks.start","tasks.complete","tasks.fail","reports.export"),covered);assertEquals(2,usableManagers());
        for(String name:List.of("manager_a","manager_b"))expect(get(login(name,200),"/api/v1/admin/users"),200,"GET","multiple-manager-access");HttpClient b=login("manager_b",200);patch(users.get("manager_b"),Map.of("active",false));expect(get(b,"/api/v1/admin/users"),401,"GET","disabled-manager");assertEquals(1,usableManagers());HttpClient a=clients.get("manager_a");UUID id=users.get("manager_a"),role=roles.get("SYSTEM_MANAGER");long auth=jdbc.queryForObject("SELECT auth_version FROM app_user WHERE id=?",Long.class,id);
        expect(send(a,"PATCH","/api/v1/admin/users/"+id,Map.of("active",false),version("app_user",id)),409,"PATCH","deny-last-deactivation");expect(send(a,"PATCH","/api/v1/admin/users/"+id,Map.of("roleIds",List.of(roles.get("EMPLOYEE"))),version("app_user",id)),409,"PATCH","deny-last-role-removal");var grants=new ArrayList<>(roleGrants(role));grants.remove("users.manage");expect(send(a,"PUT","/api/v1/admin/roles/"+role,roleBody(grants),version("app_role",role)),409,"PUT","deny-required-manager-grant-removal");expect(send(a,"DELETE","/api/v1/admin/roles/"+role,null,version("app_role",role)),409,"DELETE","deny-protected-role-deletion");assertEquals(auth,jdbc.queryForObject("SELECT auth_version FROM app_user WHERE id=?",Long.class,id));assertEquals(1,usableManagers());expect(get(a,"/api/v1/admin/users"),200,"GET","surviving-manager");
        var activated=patch(users.get("manager_b"),Map.of("active",true));String temporary=secret(object(activated.body()).get("temporaryPassword")),permanent=secret("Aa1!"+UUID.randomUUID());HttpClient forced=loginWith("manager_b",temporary,200);assertEquals(1,usableManagers());expect(send(forced,"POST","/api/v1/auth/change-password",Map.of("currentPassword",temporary,"newPassword",permanent),null),204,"POST","restored-manager-first-change");expect(get(loginWith("manager_b",permanent,200),"/api/v1/admin/users"),200,"GET","restored-second-manager");assertEquals(2,usableManagers());save("manager-continuity",Map.of("multipleManagersAllowed",true,"legitimateDeactivationWithAnotherUsableManager",true,"lastManagerDestructiveChanges409",true,"reactivatedTemporaryUserNotYetCountedUsable",true,"twoUsableManagersAfterRequiredChange",true,"concurrencyQualificationHistoricalF03StillOpen",true));
    }

    private Subject subject(String name,List<String> grants)throws Exception {UUID id=user(name,List.of("EMPLOYEE"));users.put(name,id);Fixture f=fixture(id,false);UUID role=createRole(grants);patch(id,Map.of("roleIds",List.of(role)));return new Subject(name,id,role,f);}
    private UUID createRole(List<String> grants)throws Exception {var response=send(clients.get("manager_a"),"POST","/api/v1/admin/roles",Map.of("code","S44_"+UUID.randomUUID().toString().replace("-","").toUpperCase(Locale.ROOT),"nameAr","دور اختبار معزول","descriptionAr","تعريف تحقق فقط","permissionKeys",grants),null);expect(response,201,"POST","create-isolated-role");return id(response);}
    private Map<String,Object> roleBody(List<String> grants){return Map.of("nameAr","دور اختبار معزول","descriptionAr","تعريف تحقق فقط","permissionKeys",grants);}
    private void editRole(UUID id,List<String> grants)throws Exception {expect(send(clients.get("manager_a"),"PUT","/api/v1/admin/roles/"+id,roleBody(grants),version("app_role",id)),200,"PUT","edit-current-grants");}
    private List<String> roleGrants(UUID id){return jdbc.query("SELECT permission_key FROM role_permission WHERE role_id=? ORDER BY permission_key",(r,i)->r.getString(1),id);}
    private HttpResponse<byte[]> patch(UUID id,Map<String,?> body)throws Exception {var response=send(clients.get("manager_a"),"PATCH","/api/v1/admin/users/"+id,body,version("app_user",id));expect(response,200,"PATCH","change-account-state-or-roles");return response;}
    private Keyed command(String op,Subject u)throws Exception {Fixture f=u.fixture();String path;Map<String,?> body=null;int status=200;switch(op){case "orders.create"->{path="/api/v1/orders";body=orderBody();status=201;}case "invoices.issue"->{path="/api/v1/orders/"+f.issueDraft()+"/invoice";status=201;}case "payments.confirm"->{path="/api/v1/orders/"+f.issueDraft()+"/payment";body=Map.of("amount","1.00");}case "refunds.confirm"->{path="/api/v1/orders/"+f.paid()+"/refund";body=Map.of("note","استرداد اختبار معزول");}case "tasks.create"->{path="/api/v1/tasks";body=taskBody(f.paid(),f.lines().get(3),stage(u.id()),null);status=201;}case "tasks.start","tasks.complete","tasks.fail"->{UUID task=f.taskIds().getFirst();if(!op.equals("tasks.start"))expect(send(login(u.name(),200),"POST","/api/v1/tasks/"+task+"/start",null,null),200,"POST","claim-own-fixture-task");path="/api/v1/tasks/"+task+"/"+op.substring(6);if(op.equals("tasks.fail"))body=Map.of("failureReason","سبب تحقق معزول");}case "reports.export"->{path="/api/v1/report-jobs";body=Map.of("type","order-register","filters",Map.of());status=202;}default->throw new IllegalArgumentException(op);}SecurityContextHolder.clearContext();return new Keyed(op,path,body,UUID.randomUUID().toString(),status);}
    private void cacheToken(HttpClient c)throws Exception {var response=get(c,"/api/v1/auth/csrf");assertStatus(response,200);tokens.put(c,object(response.body()));sensitive.add(tokens.get(c).get("token").toString());}
    private HttpResponse<byte[]> keySend(HttpClient c,Keyed command,boolean cached)throws Exception {if(!cached)cacheToken(c);var token=Objects.requireNonNull(tokens.get(c));var request=HttpRequest.newBuilder(URI.create(base()+command.path())).timeout(Duration.ofSeconds(45)).header(token.get("headerName").toString(),token.get("token").toString()).header("Origin",base()).header("Idempotency-Key",command.key()).header("Content-Type","application/json");return c.send(request.POST(command.body()==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(command.body()))).build(),HttpResponse.BodyHandlers.ofByteArray());}
    private HttpClient loginWith(String name,String credential,int status)throws Exception {HttpClient c=client();var response=send(c,"POST","/api/v1/auth/login",Map.of("username",prefix+name,"password",credential),null);expect(response,status,"POST","login-current-credential");return c;}
    private String secret(Object value){String s=Objects.requireNonNull(value).toString();assertFalse(s.isBlank());sensitive.add(s);return s;}
    private List<String> documentAndTaskPaths(Fixture f){return List.of("/api/v1/invoices/"+f.invoice()+"/pdf","/api/v1/receipts/"+f.receipt()+"/pdf","/api/v1/files/"+f.taskFiles().getFirst()+"/download");}
    private List<String> downloadPaths(Fixture f,UUID job){var paths=new ArrayList<>(documentAndTaskPaths(f));paths.add("/api/v1/complaints/"+f.complaint()+"/files/"+f.complaintFile());paths.add("/api/v1/reports/order-register");paths.add("/api/v1/report-jobs/"+job+"/download");return paths;}
    private void assertCompleted(Subject u,Keyed c){assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM idempotency_record WHERE actor_user_id=? AND operation=? AND idempotency_key=? AND state='COMPLETED'",Integer.class,u.id(),c.operation(),c.key()));}
    private int usableManagers(){return jdbc.queryForObject("SELECT count(DISTINCT u.id) FROM app_user u JOIN user_role ur ON ur.user_id=u.id JOIN app_role r ON r.id=ur.role_id WHERE u.active AND NOT u.must_change_password AND r.code='SYSTEM_MANAGER' AND r.protected AND EXISTS(SELECT 1 FROM role_permission p WHERE p.role_id=r.id AND p.permission_key='users.manage') AND EXISTS(SELECT 1 FROM role_permission p WHERE p.role_id=r.id AND p.permission_key='roles.manage')",Integer.class);}
    private String fingerprint()throws Exception {var values=new LinkedHashMap<String,String>();for(String table:List.of("sales_order","order_line","order_payment","order_refund","production_task","complaint","idempotency_record"))values.put(table,jdbc.queryForObject("SELECT coalesce(jsonb_agg(to_jsonb(t) ORDER BY id)::text,'[]') FROM "+table+" t",String.class));for(String table:List.of("invoice","receipt"))values.put(table,jdbc.queryForObject("SELECT coalesce(jsonb_agg(jsonb_build_object('id',id,'snapshot',snapshot_json,'storedPdfHash',md5(pdf_bytes),'recordedPdfHash',pdf_sha256) ORDER BY id)::text,'[]') FROM "+table,String.class));return sha(json.writeValueAsBytes(values));}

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
    private void assertStatus(HttpResponse<byte[]> response,int status){assertEquals(status,response.statusCode(),"Unexpected API status (response bodies excluded from evidence)");}
    private void expect(HttpResponse<byte[]> response,int expected,String method,String path){requests.add(Map.of("method",method,"path",path,"expectedStatus",expected,"actualStatus",response.statusCode(),"actualUriPath",response.request().uri().getRawPath(),"actualQuery",Objects.toString(response.request().uri().getRawQuery(),"")));assertStatus(response,expected);}
    private void save(String name,Map<String,Object> facts)throws Exception {var value=new LinkedHashMap<String,Object>(facts);value.put("instruction",44);value.put("state","PASS");value.put("runId",System.getenv("ROWAD_STALE_SESSION_RUN_ID"));value.put("requests",new ArrayList<>(requests.subList(caseStart,requests.size())));value.put("productionTouched",false);Files.writeString(evidence.resolve(name+"-case.json"),json.writeValueAsString(value));}
}

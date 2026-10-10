package com.rowad.identity;
import com.rowad.operations.BackupCommandService;
import com.rowad.testing.DisposableDatabaseGuard;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Actual TLS/CSRF/controller and rendered frontend against a marked fresh V46 DB.
 * Browser host results are fixture files, not an installed protected host worker. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named="ROWAD_OPERATIONS_VERIFY_RUN_ID",matches="[a-f0-9]{32}")
class OperationsRestoreCommandsApiTests {
    private static final String TLS_PASSWORD="Manager-TLS-Test-2026!";
    private static Path root,keyStore,commands,manifests;
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordService passwords;
    @Autowired ObjectMapper json;
    @Autowired BackupCommandService commandService;
    @Autowired org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping mappings;
    private UUID managerRole;
    private String prefix,password;
    private final List<Map<String,Object>> requests=new ArrayList<>();
    @DynamicPropertySource static void destination(DynamicPropertyRegistry p)throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        root=Path.of(System.getenv("ROWAD_OPERATIONS_VERIFY_ROOT")).toRealPath();
        assertEquals(Path.of("C:/RowadBuildCache/disposable/operations-restore").toRealPath(),root.getParent());
        assertEquals(root.resolve("cluster"),Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath());
        assertEquals(System.getenv("ROWAD_OPERATIONS_VERIFY_RUN_ID"),Files.readString(root.resolve("ROWAD_OPERATIONS_VERIFY.marker")).trim());
        keyStore=root.resolve("loopback.p12").toRealPath();commands=Files.createDirectory(root.resolve("commands"));manifests=Files.createDirectory(root.resolve("host-status"));
        p.add("server.ssl.enabled",()->true);p.add("server.ssl.key-store",()->keyStore.toUri().toString());p.add("server.ssl.key-store-type",()->"PKCS12");p.add("server.ssl.key-store-password",()->TLS_PASSWORD);
        p.add("rowad.backup.command-root",()->commands.toString());p.add("rowad.backup.command-status-manifest",()->manifests.resolve("rowad-backup-command.properties").toString());
        p.add("rowad.backup.status-manifest",()->manifests.resolve("rowad-backup-status.properties").toString());
        p.add("rowad.host.status-manifest",()->"");p.add("rowad.backup.disk-status-manifest",()->manifests.resolve("rowad-backup-disk.properties").toString());p.add("ROWAD_RENDERER_JAR",()->"");
    }
    @BeforeEach void fixtures()throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();prefix="ops23_"+UUID.randomUUID().toString().replace("-","")+"_";password="Aa1!"+UUID.randomUUID();
        managerRole=role("SYSTEM_MANAGER");user("manager",managerRole);user("creator",role("EMPLOYEE"));
        for(Path p:List.of(commands.resolve("request.pending"),commands.resolve("request.processing"),manifests.resolve("rowad-backup-command.properties")))if(Files.exists(p))Files.move(p,root.resolve("prior-"+UUID.randomUUID()+".properties"));
        heartbeat();winner(true);
    }
    private void heartbeat()throws Exception{Files.writeString(manifests.resolve("rowad-backup-worker.properties"),"schemaVersion=1\ncheckedAtUtc="+Instant.now()+"\n");}
    private void winner(boolean exists)throws Exception{String now=Instant.now().toString();Files.writeString(manifests.resolve("rowad-backup-status.properties"),"schemaVersion=1\nbackupState="+(exists?"SUCCEEDED":"NEVER")+"\n"+(exists?"lastAttemptAtUtc="+now+"\nlastSuccessfulAtUtc="+now+"\nlastSuccessfulSnapshotId="+"a".repeat(64)+"\nlastSuccessfulGenerationId=dump-20261008T000000Z-1234abcd\nlastSuccessfulCutoffUtc="+now+"\nlastSuccessfulVerificationLevel=SNAPSHOT_SANITY_CHECKED\n":"")+"restoreTestState=NOT_PERFORMED\n");}
    private String fingerprint(){String pairs=List.of("company_settings","catalog_item","sales_order","order_line","invoice","order_payment","receipt","order_refund","production_task","task_order_line_claim","task_attachment","file_object","complaint","complaint_attachment","order_review_event").stream().map(t->"'"+t+"',(SELECT coalesce(jsonb_agg(to_jsonb(r) ORDER BY to_jsonb(r)::text),'[]'::jsonb) FROM "+t+" r)").collect(java.util.stream.Collectors.joining(","));return jdbc.queryForObject("SELECT encode(sha256(convert_to(jsonb_build_object("+pairs+")::text,'UTF8')),'hex')",String.class);}
    private Map<String,String> queued(String action)throws Exception {
        var values=new LinkedHashMap<String,String>();for(String line:Files.readAllLines(commands.resolve("request.pending")))if(!line.isBlank()){String[] parts=line.split("=",2);assertNull(values.put(parts[0],parts[1]));}
        assertEquals(Set.of("schemaVersion","requestId","action","requestedAtUtc"),values.keySet());assertEquals("1",values.get("schemaVersion"));assertEquals(action,values.get("action"));UUID.fromString(values.get("requestId"));Instant.parse(values.get("requestedAtUtc"));assertTrue(Files.size(commands.resolve("request.pending"))<=512);return values;
    }
    @ParameterizedTest @ValueSource(strings={"BACKUP","RESTORE_VERIFY"})
    void fixedCommandsIgnoreClientSelectedHostPaths(String action)throws Exception {
        HttpClient manager=login("manager");String before=fingerprint();var response=send(manager,"POST","/api/v1/admin/operations/"+(action.equals("BACKUP")?"backup":"restore-verify"),Map.of("action","RESTORE_LIVE","destination","C:/RowadData/uploads","snapshotId","arbitrary","repositoryPath","client-selected","password","synthetic-not-a-host-secret"),null);
        expect(response,202,"POST",action);assertEquals(action,object(response.body()).get("action"));assertEquals("QUEUED",object(response.body()).get("state"));assertTrue(response.headers().firstValue("cache-control").orElse("").contains("no-store"));var payload=queued(action);assertEquals(payload.get("requestId"),object(response.body()).get("requestId"));assertEquals(before,fingerprint());
        evidence("fixed-"+action,Map.of("action",action,"exactFourFields",true,"clientHostPathIgnored",true,"businessRowsUnchanged",true));
    }
    @Test void restoreWithoutSuccessfulBackupCannotQueue()throws Exception {
        winner(false);String before=fingerprint();var response=send(login("manager"),"POST","/api/v1/admin/operations/restore-verify",Map.of(),null);expect(response,409,"POST","restore-verify");assertEquals("NO_VERIFIED_BACKUP",object(response.body()).get("code"));assertFalse(Files.exists(commands.resolve("request.pending")));assertEquals(before,fingerprint());evidence("restore-no-winner",Map.of("rejected",true,"queueAbsent",true));
    }
    @Test void unavailableWorkerAndUnimplementedActionsCannotQueue()throws Exception {
        Files.writeString(manifests.resolve("rowad-backup-worker.properties"),"schemaVersion=1\ncheckedAtUtc="+Instant.now().minusSeconds(600)+"\n");
        for(String path:List.of("backup","restore-verify"))expect(send(login("manager"),"POST","/api/v1/admin/operations/"+path,Map.of(),null),503,"POST",path);
        for(String action:List.of("RESTORE_LIVE","RESTORE","DELETE","backup")){var failure=assertThrows(com.rowad.operations.BusinessRuleException.class,()->commandService.request(action));assertNotNull(failure);}
        assertFalse(Files.exists(commands.resolve("request.pending")));evidence("worker-and-action-boundary",Map.of("staleWorkerDenials",2,"unsupportedActions",4,"queueAbsent",true));
    }
    @Test void bothProtectedMembershipAndGrantRequired()throws Exception {
        String before=fingerprint();for(String path:List.of("backup","restore-verify")){expect(send(login("creator"),"POST","/api/v1/admin/operations/"+path,Map.of(),null),403,"POST",path);expect(send(client(),"POST","/api/v1/admin/operations/"+path,Map.of(),null),401,"POST",path);}
        HttpClient manager=login("manager");jdbc.update("DELETE FROM role_permission WHERE role_id=? AND permission_key='operations.read'",managerRole);
        try{for(String path:List.of("backup","restore-verify"))expect(send(manager,"POST","/api/v1/admin/operations/"+path,Map.of(),null),403,"POST",path);}finally{jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) VALUES (?,?,'operations.read')",UUID.randomUUID(),managerRole);}
        assertFalse(Files.exists(commands.resolve("request.pending")));assertEquals(before,fingerprint());evidence("protected-command-authorization",Map.of("ordinaryDenials",2,"anonymousDenials",2,"membershipWithoutGrantDenials",2,"businessRowsUnchanged",true));
    }
    @Test void simultaneousCommandsOccupyOnlyOneSlotAndProcessingBlocksNewCommands()throws Exception {
        var a=login("manager");var b=login("manager");var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            var first=pool.submit(()->{start.await();return send(a,"POST","/api/v1/admin/operations/backup",Map.of(),null);});var second=pool.submit(()->{start.await();return send(b,"POST","/api/v1/admin/operations/restore-verify",Map.of(),null);});start.countDown();
            var responses=List.of(first.get(30,TimeUnit.SECONDS),second.get(30,TimeUnit.SECONDS));assertEquals(List.of(202,409),responses.stream().map(HttpResponse::statusCode).sorted().toList());
            String action=object(responses.stream().filter(r->r.statusCode()==202).findFirst().orElseThrow().body()).get("action").toString();queued(action);var rejected=object(responses.stream().filter(r->r.statusCode()==409).findFirst().orElseThrow().body());assertEquals("BACKUP_COMMAND_ACTIVE",rejected.get("code"));
            Files.move(commands.resolve("request.pending"),commands.resolve("request.processing"));for(String path:List.of("backup","restore-verify"))expect(send(a,"POST","/api/v1/admin/operations/"+path,Map.of(),null),409,"POST",path);
            evidence("single-command-slot",Map.of("simultaneousStatuses",List.of(202,409),"processingDenials",2,"exactPayload",true));
        }
    }
    @Test void retiredReplacementEndpointIsAbsent()throws Exception {
        assertTrue(mappings.getHandlerMethods().keySet().stream().noneMatch(m->m.getPatternValues().contains("/api/v1/admin/operations/restore-live")));
        String before=fingerprint();expect(send(login("manager"),"POST","/api/v1/admin/operations/restore-live",Map.of("destination","C:/RowadData"),null),403,"POST","restore-live");assertFalse(Files.exists(commands.resolve("request.pending")));assertEquals(before,fingerprint());evidence("replacement-route-absent",Map.of("status",403,"controllerMappingAbsent",true,"defaultDeny",true,"queueAbsent",true,"businessRowsUnchanged",true));
    }
    @Test void renderedManagerButtonsSubmitActualFixedCommands()throws Exception {
        String before=fingerprint();Path script=Path.of(System.getProperty("user.dir")).getParent().resolve("tests/release/operations-restore-page.mjs").toRealPath();
        Process process=new ProcessBuilder("C:/RowadBuildTools/node-v24.19.0/node-v24.19.0-win-x64/node.exe",script.toString()).redirectErrorStream(true).redirectOutput(root.resolve("browser.log").toFile()).start();
        try(var stdin=process.getOutputStream()){stdin.write(json.writeValueAsBytes(Map.of("root",root.toString(),"backendOrigin","https://127.0.0.1:"+port,"keyStore",keyStore.toString(),"usernamePrefix",prefix,"password",password)));}
        assertTrue(process.waitFor(110,TimeUnit.SECONDS));assertEquals(0,process.exitValue(),()->"See "+root.resolve("browser.log"));assertEquals("PASS",object(Files.readAllBytes(root.resolve("browser-evidence.json"))).get("state"));assertEquals(before,fingerprint());evidence("rendered-fixed-commands",Map.of("actualBrowserAndApi",true,"fixtureHostStatusOnly",true,"businessRowsUnchanged",true));
    }
    @Test void currentRestorePrimitivesRestoreFreshDatabaseAndPreserveSurvivingSource()throws Exception {
        Path script=Path.of(System.getProperty("user.dir")).getParent().resolve("tests/release/operations-restore-isolation.Tests.ps1").toRealPath();
        String before=fingerprint();Process process=new ProcessBuilder("pwsh","-NoProfile","-NonInteractive","-File",script.toString(),"-Root",root.toString()).redirectErrorStream(true).redirectOutput(root.resolve("isolation.log").toFile()).start();
        assertTrue(process.waitFor(180,TimeUnit.SECONDS));assertEquals(0,process.exitValue(),()->"See "+root.resolve("isolation.log"));assertEquals("PASS",object(Files.readAllBytes(root.resolve("isolation-evidence.json"))).get("state"));assertEquals(before,fingerprint());evidence("fresh-restore-surviving-source",Map.of("currentRestoreStageEntrypoint",true,"currentDatabaseHealthFunction",true,"sourceDatabaseStillServing",true,"businessRowsUnchanged",true));
    }
    private UUID role(String code){return jdbc.queryForObject("SELECT id FROM app_role WHERE code=?",UUID.class,code);}
    private void user(String suffix,UUID role){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES (?,?,?,'اختبار معزول',?,false)",id,prefix+suffix,prefix+suffix,passwords.hash(password.toCharArray()));jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",UUID.randomUUID(),id,role);}
    private void expect(HttpResponse<byte[]> r,int status,String method,String path){requests.add(Map.of("method",method,"path",path,"expectedStatus",status,"actualStatus",r.statusCode()));assertStatus(r,status);}
    private void evidence(String name,Map<String,Object> facts)throws Exception{var value=new LinkedHashMap<String,Object>(facts);value.put("instruction",23);value.put("state","PASS");value.put("name",name);value.put("runId",System.getenv("ROWAD_OPERATIONS_VERIFY_RUN_ID"));value.put("requests",requests);value.put("productionTouched",false);value.put("installedHostWorkerExecuted",false);Files.writeString(root.resolve(name+".json"),json.writeValueAsString(value));}
    private HttpClient client()throws Exception{KeyStore trust=KeyStore.getInstance("PKCS12");try(var input=Files.newInputStream(keyStore)){trust.load(input,TLS_PASSWORD.toCharArray());}var factory=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());factory.init(trust);SSLContext tls=SSLContext.getInstance("TLS");tls.init(null,factory.getTrustManagers(),null);return HttpClient.newBuilder().sslContext(tls).cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(10)).build();}
    private HttpClient login(String suffix)throws Exception{var client=client();assertStatus(send(client,"POST","/api/v1/auth/login",Map.of("username",prefix+suffix,"password",password),null),200);return client;}
    private HttpResponse<byte[]> send(HttpClient client,String method,String path,Map<String,?> body,Long version)throws Exception{var csrf=get(client,"/api/v1/auth/csrf");assertStatus(csrf,200);var token=object(csrf.body());String base="https://127.0.0.1:"+port;var builder=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(45)).header(token.get("headerName").toString(),token.get("token").toString()).header("Origin",base).header("Idempotency-Key",UUID.randomUUID().toString()).header("Content-Type","application/json");if(version!=null)builder.header("If-Match","\""+version+"\"");return client.send(builder.method(method,HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build(),HttpResponse.BodyHandlers.ofByteArray());}
    private HttpResponse<byte[]> get(HttpClient client,String path)throws Exception{return client.send(HttpRequest.newBuilder(URI.create("https://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(30)).GET().build(),HttpResponse.BodyHandlers.ofByteArray());}
    @SuppressWarnings("unchecked") private Map<String,Object> object(byte[] bytes){return json.readValue(bytes,Map.class);}
    private void assertStatus(HttpResponse<byte[]> response,int status){assertEquals(status,response.statusCode(),()->new String(response.body(),java.nio.charset.StandardCharsets.UTF_8));}
}

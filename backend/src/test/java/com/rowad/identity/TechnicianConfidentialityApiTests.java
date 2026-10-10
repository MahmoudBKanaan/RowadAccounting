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
@EnabledIfEnvironmentVariable(named="ROWAD_TECHNICIAN_CONFIDENTIALITY_RUN_ID",matches="[a-f0-9]{32}")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TechnicianConfidentialityApiTests {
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
        root=Path.of(System.getenv("ROWAD_TECHNICIAN_CONFIDENTIALITY_ROOT")).toRealPath();
        assertEquals(Path.of("C:/RowadBuildCache/disposable/technician-confidentiality").toRealPath(),root.getParent());
        assertEquals(root.resolve("cluster"),Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath());
        assertEquals(System.getenv("ROWAD_TECHNICIAN_CONFIDENTIALITY_RUN_ID"),Files.readString(root.resolve("ROWAD_FRESH_MIGRATION.marker")).trim());
        keyStore=root.resolve("loopback.p12").toRealPath();
        artifacts=Files.createDirectory(root.resolve("report-artifacts"));
        evidence=Files.createDirectory(Path.of(System.getenv("ROWAD_TEST_EVIDENCE_DIR")).resolve("technician-confidentiality"));
        properties.add("server.ssl.enabled",()->true);
        properties.add("server.ssl.key-store",()->keyStore.toUri().toString());
        properties.add("server.ssl.key-store-type",()->"PKCS12");
        properties.add("server.ssl.key-store-password",()->TLS_PASSWORD);
        properties.add("ROWAD_RENDERER_JAR",()->"");
        properties.add("ROWAD_REPORT_TEMP_ROOT",()->artifacts.toString());
        properties.add("rowad.backup.command-root",()->root.resolve("commands").toString());
        for(String key:List.of("rowad.backup.command-status-manifest","rowad.backup.status-manifest","rowad.host.status-manifest","rowad.backup.disk-status-manifest"))properties.add(key,()->"");
    }

    @BeforeAll void fixtures()throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        prefix="m45_"+UUID.randomUUID().toString().replace("-","").substring(0,12)+"_";password="Aa1!"+UUID.randomUUID();
        try(var document=new PDDocument();var bytes=new ByteArrayOutputStream()){document.addPage(new PDPage());document.save(bytes);pdf=bytes.toByteArray();}
        for(String code:List.of("EMPLOYEE","CASHIER","TECHNICIAN","SYSTEM_MANAGER"))roles.put(code,jdbc.queryForObject("SELECT id FROM app_role WHERE code=?",UUID.class,code));
        for(var entry:Map.of("READ",List.of("reports.read"),"EXPORT",List.of("reports.export"),"BOTH",List.of("reports.read","reports.export"),"OWN",List.of("orders.read.own"),"ALL",List.of("orders.read.all")).entrySet()){
            UUID role=UUID.randomUUID();roles.put(entry.getKey(),role);jdbc.update("INSERT INTO app_role(id,code,name_ar,protected) VALUES (?,?,'دور تحقق معزول',false)",role,"M45_"+entry.getKey());
            for(String grant:entry.getValue())jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) VALUES (?,?,?)",UUID.randomUUID(),role,grant);
        }
        Map<String,List<String>> assignments=new LinkedHashMap<>();assignments.put("plain",List.of("TECHNICIAN"));assignments.put("read",List.of("TECHNICIAN","READ"));assignments.put("export",List.of("TECHNICIAN","EXPORT"));assignments.put("own",List.of("TECHNICIAN","OWN"));assignments.put("report_own",List.of("TECHNICIAN","OWN","BOTH"));assignments.put("all",List.of("TECHNICIAN","ALL"));
        List<Principal> principals=new ArrayList<>();
        for(var e:assignments.entrySet()){
            UUID u=user(e.getKey(),e.getValue());users.put(e.getKey(),u);
            Set<String> grants=new TreeSet<>(jdbc.query("SELECT DISTINCT rp.permission_key FROM user_role ur JOIN role_permission rp ON rp.role_id=ur.role_id WHERE ur.user_id=?",(r,i)->r.getString(1),u));
            Set<String> expected=new TreeSet<>(Set.of("tasks.read.all","tasks.start","tasks.complete.assigned","tasks.fail.assigned"));
            if(e.getValue().contains("READ")||e.getValue().contains("BOTH"))expected.add("reports.read");if(e.getValue().contains("EXPORT")||e.getValue().contains("BOTH"))expected.add("reports.export");if(e.getValue().contains("OWN"))expected.add("orders.read.own");if(e.getValue().contains("ALL"))expected.add("orders.read.all");assertEquals(expected,grants,"Exact explicit technician/delegation baseline");
            assertFalse(grants.contains("documents.read.all")||grants.contains("documents.read.own")||grants.contains("catalog.manage")||grants.contains("orders.create"));
            principals.add(new Principal(e.getKey(),e.getValue(),true,false,grants,grants.contains("orders.read.all")?"ALL":grants.contains("orders.read.own")?"OWN":"NONE","ALL","NONE"));
        }matrix=List.copyOf(principals);
        users.put("manager_a",user("manager_a",List.of("SYSTEM_MANAGER")));users.put("manager_b",user("manager_b",List.of("SYSTEM_MANAGER")));
        anchor=user("foreign_anchor",List.of("EMPLOYEE","CASHIER","TECHNICIAN"));item=UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES (?,'صنف تحقق مالي',?,'PRODUCT','قطعة',8123.47,true)",item,UUID.fromString("00000000-0000-4000-8000-000000000001"));
        for(String name:List.of("own","report_own")){
            UUID u=users.get(name);jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",UUID.randomUUID(),u,roles.get("EMPLOYEE"));own.put(name,fixture(u,false));jdbc.update("DELETE FROM user_role WHERE user_id=? AND role_id=?",u,roles.get("EMPLOYEE"));
        }
        foreignFixture=fixture(anchor,false);
        var image=new java.awt.image.BufferedImage(64,64,java.awt.image.BufferedImage.TYPE_INT_RGB);for(int y=0;y<64;y++)for(int x=0;x<64;x++)image.setRGB(x,y,(x*4<<16)|(y*4<<8)|32);
        try(var bytes=new ByteArrayOutputStream()){assertTrue(javax.imageio.ImageIO.write(image,"png",bytes));raster=bytes.toByteArray();}
        actor(anchor);UUID png=uploads.stage(new MockMultipartFile("file","design.png","image/png",raster)).uploadId();UUID rasterTask=foreignFixture.taskIds().get(2);
        tasks.update(rasterTask,version("production_task",rasterTask),new TaskDraftService.Draft("مهمة مصفوفة","محتوى معزول",null,List.of(),List.of(new TaskAttachmentService.Selection(null,foreignFixture.taskFiles().get(2),AttachmentKind.DESIGN,1,foreignFixture.lines().get(2)),new TaskAttachmentService.Selection(png,null,AttachmentKind.DESIGN,2,foreignFixture.lines().get(2))),foreignFixture.paid(),List.of(foreignFixture.lines().get(2)),24));
        rasterFile=jdbc.queryForObject("SELECT file_id FROM task_attachment WHERE task_id=? AND position=2",UUID.class,rasterTask);SecurityContextHolder.clearContext();
        for(Principal p:matrix){clients.put(p.id(),login(p.id(),200));identity(clients.get(p.id()),p);}
        canaries=new TreeSet<>(List.of("8123.47","32493.88"));
        canaries.addAll(jdbc.query("SELECT gross_total::text FROM sales_order UNION SELECT net_amount::text FROM sales_order UNION SELECT vat_amount::text FROM sales_order UNION SELECT gross_after_discount::text FROM order_line",(r,i)->r.getString(1)));
    }
    private Fixture foreignFixture;
    private UUID rasterFile;
    private byte[] raster;
    private Set<String> canaries;
    Stream<Principal> principals(){return matrix.stream();}
    @BeforeEach void begin(){caseStart=requests.size();}

    @Order(1) @ParameterizedTest(name="{0}") @MethodSource("principals")
    void taskProjectionAndAuthorizedFiles(Principal p)throws Exception {
        HttpClient c=clients.get(p.id());var list=get(c,"/api/v1/tasks?size=100");expect(list,200,"GET","task-list");noMoney(object(list.body()));assertEquals(allTasks,ids(object(list.body()),"items"));
        for(Fixture f:fixturesList())for(UUID task:f.taskIds()){
            var response=get(c,"/api/v1/tasks/"+task);expect(response,200,"GET","task-detail");var detail=object(response.body());
            boolean financial=p.has("orders.read.all")||p.has("orders.read.own")&&own.get(p.id())==f;
            for(var line:maps(detail,"items")){if(financial)assertEquals("8123.47",line.get("grossAmount"));else assertNull(line.get("grossAmount"));}
            if(!financial)noMoney(detail);
            noMoney(detail.get("attachments"));assertFalse(responseText(response).contains("storageKey"));
        }
        UUID file=foreignFixture.taskFiles().getFirst();var bytes=get(c,"/api/v1/files/"+file+"/download");expect(bytes,200,"GET","authorized-design-download");assertEquals(sha(pdf),sha(bytes.body()));
        assertFalse(bytes.headers().firstValue("Content-Disposition").orElseThrow().contains("8123.47"));
        var unsupported=get(c,"/api/v1/files/"+file+"/thumbnail");expect(unsupported,422,"GET","pdf-thumbnail-unsupported");safeError(unsupported);
        var rasterDownload=get(c,"/api/v1/files/"+rasterFile+"/download");expect(rasterDownload,200,"GET","authorized-png-download");assertEquals(sha(raster),sha(rasterDownload.body()));
        var thumb=get(c,"/api/v1/files/"+rasterFile+"/thumbnail");expect(thumb,200,"GET","authorized-raster-thumbnail");assertEquals("image/png",thumb.headers().firstValue("Content-Type").orElseThrow());
        var decoded=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(thumb.body()));assertEquals(64,decoded.getWidth());assertEquals(64,decoded.getHeight());for(int y=0;y<64;y++)for(int x=0;x<64;x++)assertEquals(0xff000000|(x*4<<16)|(y*4<<8)|32,decoded.getRGB(x,y));
        for(String suffix:List.of("download","thumbnail")){var absent=get(c,"/api/v1/files/"+UUID.randomUUID()+"/"+suffix);expect(absent,404,"GET","absent-design-file");safeError(absent);}
        save("tasks-files-"+p.id(),Map.of("principal",p.id(),"allNineTaskDetails",true,"lineAmountOnlyExplicitOrderScope",true,"attachmentMetadataNoAmounts",true,"originalFileSha256",sha(pdf),"downloadSha256",sha(bytes.body()),"thumbnailPositiveControl",true));
    }
    @Order(2) @ParameterizedTest(name="{0}") @MethodSource("principals")
    void dashboardAndSearch(Principal p)throws Exception {
        HttpClient c=clients.get(p.id());var response=get(c,"/api/v1/dashboard");expect(response,200,"GET","dashboard");var body=object(response.body());
        var metrics=maps(body,"availableMetrics");var sar=metrics.stream().filter(m->"SAR".equals(m.get("unit"))).toList();
        if(p.orderScope().equals("NONE")){assertTrue(sar.isEmpty());assertTrue(metrics.stream().noneMatch(m->m.get("key").toString().startsWith("ORDERS_")||m.get("key").toString().startsWith("SALES_")));noMoney(body);}
        else {assertEquals(1,sar.size());assertEquals(p.orderScope(),sar.getFirst().get("scope"));assertEquals(p.orderScope().equals("ALL")?"97481.64":"32493.88",sar.getFirst().get("value"));}
        var selected=send(c,"PUT","/api/v1/dashboard/preferences",Map.of("metricKeys",List.of("TASKS_TOTAL","TASKS_CREATED","TASKS_IN_PROGRESS","TASKS_COMPLETED","TASKS_FAILED","SALES_THIS_MONTH_AMOUNT")),0L);
        expect(selected,p.orderScope().equals("NONE")?422:200,"PUT","dashboard-selection-authorization");if(selected.statusCode()!=200)safeError(selected);
        String number=jdbc.queryForObject("SELECT display_number FROM production_task WHERE id=?",String.class,foreignFixture.taskIds().getFirst());
        var match=get(c,"/api/v1/tasks?search="+number);expect(match,200,"GET","search-display-number");assertEquals(Set.of(foreignFixture.taskIds().getFirst()),ids(object(match.body()),"items"));noMoney(object(match.body()));
        for(String needle:List.of("8123.47","32493.88","0512345678","%27%20OR%201%3D1--","%25","%5F")){
            var found=get(c,"/api/v1/tasks?search="+needle);expect(found,200,"GET","search-no-financial-oracle");assertEquals(0,((Number)object(found.body()).get("totalElements")).longValue());noMoney(object(found.body()));
        }
        for(String path:List.of("/api/v1/orders?search=8123.47","/api/v1/catalog/items?search=8123.47","/api/v1/tasks/eligible-orders?search=8123.47","/api/v1/tasks/order-items?orderId="+foreignFixture.paid())){
            var found=get(c,path);int status=path.startsWith("/api/v1/orders")&&!p.orderScope().equals("NONE")?200:403;expect(found,status,"GET","protected-search-picker");if(status!=200)safeError(found);
        }
        save("dashboard-search-"+p.id(),Map.of("principal",p.id(),"dashboardOrderScope",p.orderScope(),"reportsDoNotAddDashboardMoney",true,"taskSearchTitleNumberOnly",true,"escapedWildcardsAndInjection",true));
    }
    @Order(3) @ParameterizedTest(name="{0}") @MethodSource("principals")
    void financialDocumentsAndSafeErrors(Principal p)throws Exception {
        HttpClient c=clients.get(p.id());
        for(Fixture f:fixturesList())for(String path:List.of("/api/v1/invoices/"+f.invoice()+"/pdf","/api/v1/receipts/"+f.receipt()+"/pdf","/api/v1/invoices/"+f.invoice()+"/render","/api/v1/receipts/"+f.receipt()+"/render","/api/v1/orders/"+f.paid()+"/quotation/pdf")){
            var r=get(c,path);expect(r,403,"GET","financial-document-denied");safeError(r);
        }
        for(String path:List.of("/api/v1/tasks?grossAmount=8123.47","/api/v1/tasks?sort=grossAmount,desc","/api/v1/tasks?size=812347","/api/v1/tasks?creatorId=8123.47","/api/v1/tasks?search=x&search=y","/api/v1/tasks/not-a-uuid","/api/v1/events?after=8123.47")){
            var r=get(c,path);expect(r,path.contains("size=812347")?422:400,"GET","malformed-filter-error");safeError(r);
        }
        var r=get(c,"/api/v1/tasks/"+UUID.randomUUID());expect(r,404,"GET","absent-task-error");safeError(r);
        for(String action:List.of("complete","fail")){r=send(c,"POST","/api/v1/tasks/"+foreignFixture.taskIds().getFirst()+"/"+action,action.equals("fail")?Map.of("failureReason","سبب تحقق"):null,null);expect(r,403,"POST","unassigned-task-denied");safeError(r);}
        r=send(c,"POST","/api/v1/orders/preview",orderBody(),null);expect(r,400,"POST","commercial-preview-unknown-input-error");safeError(r);
        r=send(c,"POST","/api/v1/orders/preview",Map.of("pricingMode","CATALOG","discountPercent",0,"items",List.of(Map.of("catalogItemId",item,"catalogVersion",0,"quantity","1.000"))),null);expect(r,403,"POST","valid-commercial-preview-denied");safeError(r);
        r=get(c,"/api/v1/tasks?sort=grossAmount:desc");expect(r,422,"GET","financial-sort-unsupported");safeError(r);
        save("documents-errors-"+p.id(),Map.of("principal",p.id(),"fifteenFinancialDocumentRoutesDenied",true,"safeMalformedAndScopeAndActionErrors",true,"reportDelegationDoesNotGrantDocuments",true));
    }
    @Order(4) @ParameterizedTest(name="{0}") @MethodSource("principals")
    void intentionallyDelegatedReportsAreIndependentAllScope(Principal p)throws Exception {
        HttpClient c=clients.get(p.id());
        for(String family:List.of("order-register","current-financial-position","payment-refund-activity","sales-by-employee","products-services","internal-vat","task-overview","technician-activity")){
            String path="/api/v1/reports/"+family+(family.equals("internal-vat")?"?dateBasis=issue":"");var response=get(c,path);expect(response,p.has("reports.read")?200:403,"GET","report-family");if(!p.has("reports.read"))safeError(response);
        }
        if(p.has("reports.read")){
            assertEquals(allOrders,pagedIds(c,"/api/v1/reports/order-register","rows"));
            var rows=maps(object(get(c,"/api/v1/reports/order-register?size=100").body()),"rows");assertTrue(rows.stream().anyMatch(r->foreignFixture.paid().toString().equals(Objects.toString(r.get("id")))));assertTrue(json.writeValueAsString(rows).contains("32493.88"),"Positive report financial canary");
            if(p.orderScope().equals("OWN")){var foreignOrder=get(c,"/api/v1/orders/"+foreignFixture.paid());expect(foreignOrder,404,"GET","own-orders-still-hide-foreign");safeError(foreignOrder);}
        }
        var response=send(c,"POST","/api/v1/report-jobs",Map.of("type","order-register","filters",Map.of()),null);expect(response,p.has("reports.export")?202:403,"POST","report-export");
        if(p.has("reports.export")){
            UUID job=id(response);assertEquals(allOrders.size(),jdbc.queryForObject("SELECT row_count FROM report_job_dataset WHERE job_id=?",Integer.class,job));
            assertTrue(jdbc.queryForObject("SELECT rows_json::text FROM report_job_dataset_part WHERE job_id=? AND part_number=0",String.class,job).contains("32493.88"));ready(job);
            var file=get(c,"/api/v1/report-jobs/"+job+"/download");expect(file,200,"GET","delegated-report-artifact");assertEquals(sha(pdf),sha(file.body()));
            var denial=get(clients.get("plain"),"/api/v1/report-jobs/"+job+"/download");expect(denial,403,"GET","plain-technician-export-denied");safeError(denial);
        }else safeError(response);
        save("reports-"+p.id(),Map.of("principal",p.id(),"readGrant",p.has("reports.read"),"exportGrant",p.has("reports.export"),"scopeIndependent",true,"ordinaryOrderScope",p.orderScope(),"allOrders",allOrders.size(),"exportDatasetActuallyMaterialized",p.has("reports.export"),"artifactFixtureOnlyNotRendererProof",true));
    }

    @Order(5) @Test void actualSseReplayAndLiveBusinessEventsContainOnlyHints()throws Exception {
        UUID sentinel=foreignFixture.taskIds().get(1);List<String> names=List.of("plain","read","own","all");
        var executor=java.util.concurrent.Executors.newFixedThreadPool(4);var streams=new ArrayList<HttpResponse<java.io.InputStream>>();var futures=new LinkedHashMap<String,java.util.concurrent.Future<List<Map<String,Object>>>>();
        try{
            for(String name:names){var response=clients.get(name).send(HttpRequest.newBuilder(URI.create(base()+"/api/v1/events?after=0")).timeout(Duration.ofSeconds(30)).GET().build(),HttpResponse.BodyHandlers.ofInputStream());assertEquals(200,response.statusCode());requests.add(Map.of("method","GET","path","sse-replay-live-"+name,"expectedStatus",200,"actualStatus",response.statusCode()));streams.add(response);
                futures.put(name,executor.submit(()->{List<Map<String,Object>> changes=new ArrayList<>();try(var reader=new java.io.BufferedReader(new java.io.InputStreamReader(response.body(),java.nio.charset.StandardCharsets.UTF_8))){String event="",data="";String line;while((line=reader.readLine())!=null){if(line.startsWith("event:"))event=line.substring(6).strip();else if(line.startsWith("data:"))data=line.substring(5).strip();else if(line.isEmpty()){if(event.equals("change")){var notice=object(data.getBytes(java.nio.charset.StandardCharsets.UTF_8));assertEquals(Set.of("eventId","type","entityId","entityVersion"),notice.keySet());noMoney(notice);changes.add(notice);if("TASK_COMPLETED".equals(notice.get("type"))&&sentinel.toString().equals(notice.get("entityId")))return changes;}event="";data="";}}throw new AssertionError("SSE ended before live completion sentinel");}}));
            }
            actor(anchor);UUID live=draft();invoices.issue(live,UUID.randomUUID().toString());payments.confirm(live,money("8123.47"),UUID.randomUUID().toString());SecurityContextHolder.clearContext();UUID invoice=jdbc.queryForObject("SELECT id FROM invoice WHERE order_id=?",UUID.class,live);
            expect(send(clients.get("plain"),"POST","/api/v1/tasks/"+sentinel+"/start",null,null),200,"POST","sse-live-task-start");expect(send(clients.get("plain"),"POST","/api/v1/tasks/"+sentinel+"/complete",null,null),200,"POST","sse-live-task-complete");
            Map<String,Object> delivered=new LinkedHashMap<>();
            for(String name:names){var notices=futures.get(name).get(25,java.util.concurrent.TimeUnit.SECONDS);assertFalse(notices.isEmpty());assertTrue(notices.stream().anyMatch(n->"TASK_STARTED".equals(n.get("type"))&&sentinel.toString().equals(n.get("entityId"))));
                var financial=notices.stream().filter(n->!n.get("type").toString().startsWith("TASK_")).toList();
                if(Set.of("plain","read").contains(name))assertTrue(financial.isEmpty(),"No order/invoice hints for technician or report-only technician");
                if(name.equals("own")){assertFalse(financial.isEmpty());Set<String> permitted=new HashSet<>();Fixture f=own.get("own");for(UUID id:List.of(f.draft(),f.issueDraft(),f.paid(),f.invoice()))permitted.add(id.toString());assertTrue(financial.stream().allMatch(n->permitted.contains(n.get("entityId").toString())));}
                if(name.equals("all")){assertTrue(financial.stream().anyMatch(n->"ORDER_PAID".equals(n.get("type"))&&live.toString().equals(n.get("entityId"))));assertTrue(financial.stream().anyMatch(n->"INVOICE_ISSUED".equals(n.get("type"))&&invoice.toString().equals(n.get("entityId"))));}
                delivered.put(name,notices);
            }
            save("sse-replay-live",Map.of("actualSerializedNotices",delivered,"fourFieldAllowlist",true,"replayAndLiveSentinel",true,"reportsDoNotGrantOrderHints",true,"explicitOwnOrderHintsScoped",true,"noAmountsInAnyNotice",true));
        }finally{for(var response:streams)response.body().close();executor.shutdownNow();SecurityContextHolder.clearContext();}
    }
    @Order(6) @Test void characterizeUploadedBusinessTextAndPdfWithoutClaimingRedaction()throws Exception {
        Fixture f=foreignFixture;UUID task=f.taskIds().get(2);actor(anchor);
        byte[] prior=pdf;
        try(var document=new PDDocument();var bytes=new ByteArrayOutputStream()){
            var page=new PDPage();document.addPage(page);try(var content=new org.apache.pdfbox.pdmodel.PDPageContentStream(document,page)){content.beginText();content.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA),12);content.newLineAtOffset(30,700);content.showText("UPLOADER PROVIDED COMMERCIAL TEXT 8123.47 SAR");content.endText();}document.save(bytes);pdf=bytes.toByteArray();
        }
        try{UUID upload=stage(anchor);actor(anchor);tasks.update(task,version("production_task",task),new TaskDraftService.Draft("Uploaded design","Uploader provided price 8123.47 SAR",null,List.of(),List.of(new TaskAttachmentService.Selection(upload,null,AttachmentKind.DESIGN,1,f.lines().get(2))),f.paid(),List.of(f.lines().get(2)),24));SecurityContextHolder.clearContext();
            UUID file=jdbc.queryForObject("SELECT file_id FROM task_attachment WHERE task_id=?",UUID.class,task);var detail=get(clients.get("plain"),"/api/v1/tasks/"+task);expect(detail,200,"GET","uploaded-text-characterization");assertTrue(object(detail.body()).get("description").toString().contains("8123.47"));assertNull(maps(object(detail.body()),"items").getFirst().get("grossAmount"));
            var download=get(clients.get("plain"),"/api/v1/files/"+file+"/download");expect(download,200,"GET","uploaded-pdf-characterization");assertEquals(sha(pdf),sha(download.body()));try(var document=org.apache.pdfbox.Loader.loadPDF(download.body())){assertTrue(new org.apache.pdfbox.text.PDFTextStripper().getText(document).contains("8123.47 SAR"));}
            var thumbnail=get(clients.get("plain"),"/api/v1/files/"+file+"/thumbnail");expect(thumbnail,422,"GET","uploaded-pdf-thumbnail-characterization");safeError(thumbnail);
            save("uploaded-content-boundary",Map.of("technicianReadsUploaderProvidedAmount",true,"systemGrossAmountStillNull",true,"uploadedPdfSha256",sha(pdf),"downloadSha256",sha(download.body()),"automaticRedactionImplemented",false,"unqualifiedNoCommercialAmountsClaim",false,"finding","C45-R01"));
        }finally{pdf=prior;SecurityContextHolder.clearContext();}
    }
    @AfterAll void noFixtureCredentialInCaseEvidence()throws Exception {for(var path:Files.list(evidence).toList()){String text=Files.readString(path);assertFalse(text.contains(password));for(var client:clients.values())for(var cookie:((CookieManager)client.cookieHandler().orElseThrow()).getCookieStore().getCookies())assertFalse(text.contains(cookie.getValue()),"Session credential in case evidence");}}
    private List<Fixture> fixturesList(){return List.of(own.get("own"),own.get("report_own"),foreignFixture);}
    private String responseText(HttpResponse<byte[]> r){return new String(r.body(),java.nio.charset.StandardCharsets.UTF_8);}
    private static final Set<String> MONEY_KEYS=Set.of("grossAmount","grossPrice","priceValue","grossTotal","netAmount","vatAmount","grossAfterDiscount","grossBeforeDiscount","grossUnitPrice","unitPrice","paidAmount","remainingAmount","discountAmount","totalBeforeDiscount","amount","paymentAmount","refundAmount","snapshotJson","storageKey","storagePath");
    private void noMoney(Object value){if(value instanceof Map<?,?> map){for(var entry:map.entrySet()){assertFalse(MONEY_KEYS.contains(entry.getKey().toString())&&entry.getValue()!=null,"Unexpected non-null financial/storage field: "+entry.getKey());noMoney(entry.getValue());}}else if(value instanceof Collection<?> rows){for(Object row:rows)noMoney(row);}else if(value!=null){String encoded=value.toString();for(String canary:canaries)assertFalse(encoded.contains(canary),"Unexpected financial canary");}}
    private void safeError(HttpResponse<byte[]> r){assertTrue(r.statusCode()>=400);String body=responseText(r);noMoney(object(r.body()));for(String marker:List.of("gross_total","gross_after_discount","JdbcTemplate","org.postgresql","SELECT ","FROM sales_order","password_hash","C:\\","java.lang."))assertFalse(body.contains(marker),"Unsafe error detail");}

    private Fixture fixture(UUID owner,boolean assigned)throws Exception {
        actor(owner);UUID draft=draft(),issueDraft=draft(),paid=draft(4);invoices.issue(paid,UUID.randomUUID().toString());actor(anchor);payments.confirm(paid,money("32493.88"),UUID.randomUUID().toString());actor(owner);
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
    private void save(String name,Map<String,Object> facts)throws Exception {var value=new LinkedHashMap<String,Object>(facts);value.put("instruction",45);value.put("state","PASS");value.put("runId",System.getenv("ROWAD_TECHNICIAN_CONFIDENTIALITY_RUN_ID"));value.put("requests",new ArrayList<>(requests.subList(caseStart,requests.size())));value.put("productionTouched",false);Files.writeString(evidence.resolve(name+"-case.json"),json.writeValueAsString(value));}
}

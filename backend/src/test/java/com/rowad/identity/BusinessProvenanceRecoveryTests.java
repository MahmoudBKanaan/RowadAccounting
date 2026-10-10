package com.rowad.identity;

import com.rowad.complaints.ComplaintService;
import com.rowad.documents.InvoiceService;
import com.rowad.orders.*;
import com.rowad.payments.PaymentService;
import com.rowad.payments.RefundService;
import com.rowad.shared.api.*;
import com.rowad.tasks.*;
import com.rowad.tasks.files.*;
import com.rowad.testing.DisposableDatabaseGuard;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

/** Actual authenticated services/transactions and current PostgreSQL constraints.
 * Invoked before backup and in a separate JVM after source deletion/fresh restore. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_PROVENANCE_RECOVERY_PHASE", matches = "source|restored")
class BusinessProvenanceRecoveryTests {
    private static Path root;
    private static String phase;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordService passwords;
    @Autowired ObjectMapper json;
    @Autowired OrderService orders;
    @Autowired OrderQueryService orderQueries;
    @Autowired InvoiceService invoices;
    @Autowired PaymentService payments;
    @Autowired RefundService refunds;
    @Autowired TaskDraftService drafts;
    @Autowired TaskExecutionService execution;
    @Autowired TaskDetailService taskDetails;
    @Autowired ComplaintService complaints;
    @Autowired OrderReviewService reviews;
    @Autowired TemporaryUploadService uploads;
    @Autowired FileStore files;
    @Autowired ScopedReadService reads;
    @Autowired IdentityAdministrationService administration;
    @Autowired UserAdminService users;

    @DynamicPropertySource static void guardedDestination(DynamicPropertyRegistry properties) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        root = Path.of(System.getenv("ROWAD_PROVENANCE_RECOVERY_ROOT")).toRealPath();
        assertEquals(Path.of("C:/RowadBuildCache/disposable/business-provenance").toRealPath(), root.getParent());
        assertEquals(root.resolve("cluster"), Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath());
        assertEquals(System.getenv("ROWAD_PROVENANCE_RECOVERY_RUN_ID"), Files.readString(root.resolve("ROWAD_PROVENANCE_RECOVERY.marker")).trim());
        phase = System.getenv("ROWAD_PROVENANCE_RECOVERY_PHASE");
        Path uploadRoot = Path.of(System.getenv("ROWAD_UPLOAD_ROOT")).toRealPath();
        assertEquals("source".equals(phase) ? root.resolve("uploads") : root.resolve("restored/uploads"), uploadRoot);
        properties.add("rowad.upload.root", () -> uploadRoot.toString());
    }
    @AfterEach void clearActor() { SecurityContextHolder.clearContext(); }

    @Test void retainedBusinessActorsAndEventsSurviveRecovery() throws Exception {
        Map<String,Object> sample;
        if ("source".equals(phase)) {
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM app_user", Integer.class));
            sample = createThroughAuthenticatedServices();
            Files.writeString(root.resolve("expected-business-actors.json"), json.writeValueAsString(sample));
        } else {
            sample = object(Files.readString(root.resolve("expected-business-actors.json")));
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM spring_session", Integer.class));
        }
        checkExpectedActors(sample);
        checkReadableHistory(sample);
        String fingerprintBefore = fullRetainedRowFingerprint();
        Map<String,Object> retained = retainedRecords();
        if ("source".equals(phase)) {
            Files.writeString(root.resolve("source-retained-records.json"), json.writeValueAsString(retained));
            Files.writeString(root.resolve("source-business-fingerprint.txt"), fingerprintBefore);
        } else {
            assertEquals(object(Files.readString(root.resolve("source-retained-records.json"))), retained);
            assertEquals(Files.readString(root.resolve("source-business-fingerprint.txt")), fingerprintBefore);
        }
        Map<String,Object> downloads = checkAuthorizedFiles(sample);
        assertEquals(fingerprintBefore, fullRetainedRowFingerprint(), "Verification reads must not rewrite retained provenance");
        assertActorForeignKeys(sample);
        assertEquals(fingerprintBefore, fullRetainedRowFingerprint(), "Rejected actor deletes must preserve business history");
        Map<String,Object> evidence = new LinkedHashMap<>();
        evidence.put("instruction", 19); evidence.put("phase", phase); evidence.put("state", "PASS");
        evidence.put("runId", System.getenv("ROWAD_PROVENANCE_RECOVERY_RUN_ID"));
        evidence.put("businessFingerprint", fingerprintBefore); evidence.put("counts", counts());
        evidence.put("expectedDistinctActors", 9); evidence.put("knownExpectedActorsChecked", true);
        evidence.put("authenticatedServiceHistoryReads", true); evidence.put("originalSnapshotLabelsRetained", true);
        evidence.put("inactiveHistoricalActorsRetained", 5); evidence.put("actorForeignKeyDeleteRejections", 9);
        evidence.put("authorizedFileDownloads", downloads); evidence.put("completeApiAudit", false);
        evidence.put("generalReadDenialLoginAttemptHistoryClaimed", false);
        Files.writeString(root.resolve(phase + "-provenance-evidence.json"), json.writeValueAsString(evidence));
    }

    private Map<String,Object> createThroughAuthenticatedServices() throws Exception {
        Map<String,Object> s = new LinkedHashMap<>();
        for (String name : List.of("creator","issuer","cashier1","cashier2","refundActor","completedTechnician","failedTechnician","complaintDecider","reviewer")) {
            String role = name.equals("creator") ? "EMPLOYEE" : name.contains("Technician") ? "TECHNICIAN" : Set.of("issuer","cashier1","cashier2").contains(name) ? "CASHIER" : "SYSTEM_MANAGER";
            s.put(name, user(role, name).toString());
        }
        assertEquals(9, s.values().stream().distinct().count());
        UUID item = UUID.randomUUID();
        // Catalog/user inserts are fixture preparation, not fake provenance writes.
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES (?,'صنف تأهيل مستقل',?,'PRODUCT','قطعة',115.00,true)", item, UUID.fromString("00000000-0000-4000-8000-000000000001"));
        actor(id(s,"creator"));
        UUID order = orders.create(new OrderCreateRequestDto("عميل تأهيل معزول", "0512345678", null, null, "MANUAL", 0,
                List.of(new OrderItemRequestDto(item,0L,new QuantityAmount(new BigDecimal("1.000")),"بند أول",money("57.50")),
                        new OrderItemRequestDto(item,0L,new QuantityAmount(new BigDecimal("1.000")),"بند ثان",money("57.50")))), key()).resourceId();
        s.put("order",order.toString());
        actor(id(s,"reviewer")); reviews.decide(order,0,new OrderReviewService.Decision("ACCEPT","قبول تاريخي"));
        actor(id(s,"creator"));
        var detail=orderQueries.detail(order);
        orders.update(order,detail.version(),new OrderUpdateRequest("عميل بعد تعديل", "0512345678", null, null,"MANUAL",0,
                detail.lines().stream().map(line -> new OrderUpdateRequest.Line(line.id(),item,null,new QuantityAmount(new BigDecimal("1.000")),"تعديل يحتفظ بالهوية",money("57.50"),false)).toList()));
        actor(id(s,"reviewer"));
        var review=reviews.detail(order);
        review=reviews.decide(order,review.order().reviewVersion(),new OrderReviewService.Decision("INVESTIGATE","سبب تحقيق محفوظ"));
        reviews.decide(order,review.order().reviewVersion(),new OrderReviewService.Decision("ACCEPT","قرار نهائي محفوظ"));
        actor(id(s,"issuer")); s.put("invoice",invoices.issue(order,key()).resourceId().toString());
        actor(id(s,"cashier1")); var first=object(payments.confirm(order,money("20.00"),key()).bodyJson());
        s.put("payment1",first.get("id")); s.put("receipt1",first.get("receiptId"));
        actor(id(s,"cashier2")); var last=object(payments.confirm(order,money("95.00"),key()).bodyJson());
        s.put("payment2",last.get("id")); s.put("receipt2",last.get("receiptId"));
        actor(id(s,"creator"));
        var lines=orderQueries.detail(order).lines();
        s.put("completedTask",task(order,lines.get(0).id(),"مهمة مكتملة").toString());
        s.put("failedTask",task(order,lines.get(1).id(),"مهمة فاشلة").toString());
        actor(id(s,"completedTechnician")); execution.start(id(s,"completedTask"),key());
        actor(id(s,"failedTechnician"));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,()->execution.complete(id(s,"completedTask"),key()));
        execution.start(id(s,"failedTask"),key()); execution.fail(id(s,"failedTask"),key(),"تعذر التنفيذ بسبب محفوظ");
        actor(id(s,"completedTechnician")); execution.complete(id(s,"completedTask"),key());
        actor(id(s,"creator"));
        UUID complaintUpload=upload("complaint.pdf");
        s.put("acceptedComplaint",complaints.create(new ComplaintService.CreateRequest(false,"OTHER","شكوى بقرار قبول","تفاصيل محفوظة",List.of(complaintUpload))).id().toString());
        actor(id(s,"failedTechnician"));
        s.put("anonymousComplaint",complaints.create(new ComplaintService.CreateRequest(true,"OTHER","شكوى مجهولة العرض","هوية الخادم محفوظة",List.of())).id().toString());
        actor(id(s,"complaintDecider"));
        complaints.decide(id(s,"acceptedComplaint"),new ComplaintService.Decision("ACCEPTED","رد قبول مطلوب ومحفوظ",0));
        complaints.decide(id(s,"anonymousComplaint"),new ComplaintService.Decision("REJECTED","رد رفض مطلوب ومحفوظ",0));
        actor(id(s,"refundActor")); s.put("refund",refunds.confirm(order,"استرداد كامل بعد دفعتين",key()).resourceId().toString());
        // Current administration changes roles/names/activity, never historical actors.
        UUID employeeRole=jdbc.queryForObject("SELECT id FROM app_role WHERE code='EMPLOYEE'",UUID.class);
        for (String name : List.of("issuer","cashier1","completedTechnician","complaintDecider","reviewer")) {
            UUID user=id(s,name); long version=jdbc.queryForObject("SELECT version FROM app_user WHERE id=?",Long.class,user);
            users.patch(user,version,new UserAdminService.PatchUser(null,"اسم حالي معدل "+name,null,null));
            administration.replaceUserRoles(user,Set.of(employeeRole)); administration.disable(user,false);
        }
        return s;
    }
    private void checkExpectedActors(Map<String,Object> s) {
        assertEquals(id(s,"creator"),field("sales_order","created_by",id(s,"order")));
        assertEquals(id(s,"issuer"),field("invoice","issued_by",id(s,"invoice")));
        for (int n=1;n<=2;n++) {
            assertEquals(id(s,"cashier"+n),field("order_payment","confirmed_by",id(s,"payment"+n)));
            assertEquals(id(s,"cashier"+n),field("receipt","issued_by",id(s,"receipt"+n)));
            assertEquals(id(s,"payment"+n),field("receipt","payment_id",id(s,"receipt"+n)));
            assertEquals(id(s,"cashier"+n).toString(),jdbc.queryForObject("SELECT snapshot_json->>'issuedBy' FROM receipt WHERE id=?",String.class,id(s,"receipt"+n)));
            assertEquals("مصدر محفوظ cashier"+n,jdbc.queryForObject("SELECT snapshot_json->>'cashierDisplayName' FROM receipt WHERE id=?",String.class,id(s,"receipt"+n)));
        }
        assertEquals("20.00",jdbc.queryForObject("SELECT gross_amount::text FROM order_payment WHERE id=?",String.class,id(s,"payment1")));
        assertEquals("95.00",jdbc.queryForObject("SELECT gross_amount::text FROM order_payment WHERE id=?",String.class,id(s,"payment2")));
        assertEquals(id(s,"refundActor"),field("order_refund","confirmed_by",id(s,"refund")));
        assertEquals(id(s,"payment2"),field("order_refund","payment_id",id(s,"refund")));
        assertEquals("115.00",jdbc.queryForObject("SELECT gross_amount::text FROM order_refund WHERE id=?",String.class,id(s,"refund")));
        assertEquals(id(s,"issuer").toString(),jdbc.queryForObject("SELECT snapshot_json->>'issuedBy' FROM invoice WHERE id=?",String.class,id(s,"invoice")));
        assertEquals("مصدر محفوظ issuer",jdbc.queryForObject("SELECT snapshot_json->>'issuerDisplayName' FROM invoice WHERE id=?",String.class,id(s,"invoice")));
        for (String task : List.of("completed","failed")) {
            UUID taskId=id(s,task+"Task"); assertEquals(id(s,"creator"),field("production_task","created_by",taskId));
            assertEquals(id(s,task+"Technician"),field("production_task","assigned_technician_id",taskId));
            assertTrue(jdbc.queryForObject("SELECT started_at IS NOT NULL AND ended_at>=started_at AND status=? FROM production_task WHERE id=?",Boolean.class,task.equals("completed")?"COMPLETED":"FAILED",taskId));
        }
        assertEquals("تعذر التنفيذ بسبب محفوظ",jdbc.queryForObject("SELECT failure_reason FROM production_task WHERE id=?",String.class,id(s,"failedTask")));
        assertEquals(id(s,"creator"),field("complaint","submitted_by",id(s,"acceptedComplaint")));
        assertEquals(id(s,"failedTechnician"),field("complaint","submitted_by",id(s,"anonymousComplaint")));
        for (String c:List.of("acceptedComplaint","anonymousComplaint")) {
            assertEquals(id(s,"complaintDecider"),field("complaint","decided_by",id(s,c)));
            assertTrue(jdbc.queryForObject("SELECT decided_at>=created_at AND btrim(decision_reply)<>'' FROM complaint WHERE id=?",Boolean.class,id(s,c)));
        }
        assertEquals(id(s,"reviewer"),field("sales_order","reviewed_by",id(s,"order")));
        var history=jdbc.query("SELECT action,actor_id,note,order_version,created_at FROM order_review_event WHERE order_id=? ORDER BY order_version,id",(r,i)->Map.of("action",r.getString(1),"actor",r.getObject(2,UUID.class).toString(),"note",r.getString(3)==null?"":r.getString(3),"version",r.getLong(4),"at",r.getTimestamp(5).toInstant().toString()),id(s,"order"));
        assertEquals(List.of("ACCEPT","RESET","INVESTIGATE","ACCEPT"),history.stream().map(e->e.get("action")).toList());
        assertEquals(List.of(id(s,"reviewer").toString(),id(s,"creator").toString(),id(s,"reviewer").toString(),id(s,"reviewer").toString()),history.stream().map(e->e.get("actor")).toList());
        assertEquals("سبب تحقيق محفوظ",history.get(2).get("note"));
        assertEquals(5,jdbc.queryForObject("SELECT count(*) FROM app_user WHERE active=false",Integer.class));
        assertEquals(9,jdbc.queryForObject("SELECT count(*) FROM app_user",Integer.class));
    }
    private void checkReadableHistory(Map<String,Object> s) {
        actor(id(s,"refundActor")); var order=orderQueries.detail(id(s,"order"));
        assertEquals("REFUNDED",order.status()); assertEquals(id(s,"creator"),order.createdBy());
        assertEquals(id(s,"issuer"),order.invoice().issuedBy()); assertEquals(2,order.payments().size());
        assertEquals(id(s,"refundActor"),order.refund().confirmedBy());
        assertEquals(id(s,"completedTechnician"),taskDetails.get(id(s,"completedTask")).assignedTechnicianId());
        assertEquals("FAILED",taskDetails.get(id(s,"failedTask")).status());
        assertEquals("رد قبول مطلوب ومحفوظ",complaints.detail(id(s,"acceptedComplaint")).complaint().decisionReply());
        assertNull(complaints.detail(id(s,"anonymousComplaint")).complaint().creatorName());
        assertEquals(4,reviews.detail(id(s,"order")).history().size());
    }
    private Map<String,Object> checkAuthorizedFiles(Map<String,Object> s) throws Exception {
        actor(id(s,"creator")); Map<String,Object> result=new LinkedHashMap<>();
        for (String task:List.of("completedTask","failedTask")) {
            UUID file=taskDetails.get(id(s,task)).attachments().getFirst().id();
            var ref=reads.taskFile(file); var blob=new FileStore.Blob(ref.storageKey(),ref.downloadName(),ref.byteSize(),ref.mimeClassification(),ref.sha256());
            result.put(task,download(blob));
        }
        UUID complaintFile=complaints.detail(id(s,"acceptedComplaint")).attachments().getFirst().id();
        result.put("complaint",download(complaints.download(id(s,"acceptedComplaint"),complaintFile)));
        actor(id(s,"refundActor")); result.put("complaintManager",download(complaints.download(id(s,"acceptedComplaint"),complaintFile)));
        return result;
    }
    private Map<String,Object> download(FileStore.Blob blob) throws Exception {
        var out=new ByteArrayOutputStream(); files.copyFinal(blob,out); var bytes=out.toByteArray();
        assertEquals(blob.byteSize(),bytes.length); assertEquals(blob.sha256(),sha(bytes));
        return Map.of("storageKey",blob.storageKey().toString(),"sha256",sha(bytes),"bytes",bytes.length);
    }
    private void assertActorForeignKeys(Map<String,Object> s) {
        for (String actor:List.of("creator","issuer","cashier1","cashier2","refundActor","completedTechnician","failedTechnician","complaintDecider","reviewer")) {
            assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->jdbc.update("DELETE FROM app_user WHERE id=?",id(s,actor)));
        }
    }
    private Map<String,Object> retainedRecords() { return object(jdbc.queryForObject("SELECT jsonb_build_object('orders',(SELECT jsonb_agg(to_jsonb(t) ORDER BY id) FROM sales_order t),'invoices',(SELECT jsonb_agg(to_jsonb(t) ORDER BY id) FROM invoice t),'payments',(SELECT jsonb_agg(to_jsonb(t) ORDER BY id) FROM order_payment t),'receipts',(SELECT jsonb_agg(to_jsonb(t) ORDER BY id) FROM receipt t),'refunds',(SELECT jsonb_agg(to_jsonb(t) ORDER BY id) FROM order_refund t),'tasks',(SELECT jsonb_agg(to_jsonb(t) ORDER BY id) FROM production_task t),'complaints',(SELECT jsonb_agg(to_jsonb(t) ORDER BY id) FROM complaint t),'reviews',(SELECT jsonb_agg(to_jsonb(t) ORDER BY id) FROM order_review_event t))::text",String.class)); }
    private Map<String,Object> counts() { Map<String,Object> count=new LinkedHashMap<>(); for(String table:List.of("sales_order","invoice","order_payment","receipt","order_refund","production_task","task_order_line_claim","complaint","order_review_event","task_attachment","complaint_attachment","file_object","idempotency_record","domain_event")) count.put(table,jdbc.queryForObject("SELECT count(*) FROM "+table,Long.class)); return count; }
    private String fullRetainedRowFingerprint() {
        String pairs=List.of("app_user","app_role","user_role","role_permission","sales_order","order_line","invoice","receipt","order_payment","order_refund","production_task","task_order_line","task_order_line_claim","task_attachment","file_object","complaint","complaint_attachment","order_review_event","idempotency_record","domain_event","document_job").stream()
                .map(t->"'"+t+"',(SELECT coalesce(jsonb_agg(to_jsonb(r) ORDER BY to_jsonb(r)::text),'[]'::jsonb) FROM "+t+" r)").collect(java.util.stream.Collectors.joining(","));
        return jdbc.queryForObject("SELECT encode(sha256(convert_to(jsonb_build_object("+pairs+")::text,'UTF8')),'hex')",String.class);
    }
    private UUID user(String role,String label) {
        UUID id=UUID.randomUUID(); String name="provenance_"+id.toString().replace("-","");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES (?,?,?,?,?,false)",id,name,name,"مصدر محفوظ "+label,passwords.hash(("Aa1"+UUID.randomUUID()).toCharArray()));
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role WHERE code=?",UUID.randomUUID(),id,role); return id;
    }
    private UUID task(UUID order,UUID line,String title) throws Exception { UUID upload=upload(title+".pdf"); return drafts.create(new TaskDraftService.Draft(title,"تفاصيل","شروط",List.of(),List.of(new TaskAttachmentService.Selection(upload,null,AttachmentKind.DESIGN,1,line)),order,List.of(line),24),key()).resourceId(); }
    private UUID upload(String name) throws Exception { return uploads.stage(new MockMultipartFile("file",name,"application/pdf",("%PDF-1.7\n"+System.getenv("ROWAD_PROVENANCE_RECOVERY_RUN_ID")+name+"\n%%EOF\n").getBytes(StandardCharsets.UTF_8))).uploadId(); }
    private void actor(UUID id) { long version=jdbc.queryForObject("SELECT auth_version FROM app_user WHERE id=?",Long.class,id); SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(new SessionActor(id,version),null,List.of())); }
    private UUID field(String table,String field,UUID id) { return jdbc.queryForObject("SELECT "+field+" FROM "+table+" WHERE id=?",UUID.class,id); }
    private UUID id(Map<String,Object> s,String name) { return UUID.fromString(s.get(name).toString()); }
    private MoneyAmount money(String value) { return new MoneyAmount(new BigDecimal(value)); }
    private String key() { return UUID.randomUUID().toString(); }
    private String sha(byte[] bytes) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
    @SuppressWarnings("unchecked") private Map<String,Object> object(String value) { return json.readValue(value,Map.class); }
}

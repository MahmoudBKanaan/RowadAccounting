package com.rowad.identity;

import com.rowad.orders.*;
import com.rowad.shared.api.*;
import com.rowad.tasks.files.TemporaryUploadService;
import com.rowad.testing.DisposableDatabaseGuard;
import java.math.BigDecimal;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.sql.*;
import java.time.Duration;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.*;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Instruction 55: fresh real HTTPS controllers and PostgreSQL, configured and
 * legacy manual pricing, locked-order history. No approval gate added. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named="ROWAD_LOCKED_REVIEW_RUN_ID",matches="[a-f0-9]{32}")
class LockedPriceReviewApiTests {
    private static final String TLS_PASSWORD="Manager-TLS-Test-2026!";
    private static Path root,keyStore;
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordService passwords;
    @Autowired ObjectMapper json;
    @Autowired TemporaryUploadService uploads;
    private String prefix,password;
    private UUID manager,secondManager,creator,cashier,technician,item;
    private final List<UUID> fixtureUsers=new ArrayList<>();
    private final List<Map<String,Object>> requests=new ArrayList<>();
    @DynamicPropertySource static void destination(DynamicPropertyRegistry properties)throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();root=Path.of(System.getenv("ROWAD_LOCKED_REVIEW_ROOT")).toRealPath();
        assertEquals(Path.of("C:/RowadBuildCache/disposable/locked-price-review").toRealPath(),root.getParent());
        assertEquals(root.resolve("cluster"),Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath());
        assertEquals(System.getenv("ROWAD_LOCKED_REVIEW_RUN_ID"),Files.readString(root.resolve("ROWAD_LOCKED_REVIEW.marker")).trim());
        keyStore=root.resolve("loopback.p12").toRealPath();
        properties.add("server.ssl.enabled",()->true);properties.add("server.ssl.key-store",()->keyStore.toUri().toString());
        properties.add("server.ssl.key-store-type",()->"PKCS12");properties.add("server.ssl.key-store-password",()->TLS_PASSWORD);
        properties.add("spring.datasource.hikari.maximum-pool-size",()->8);
        // Isolated fixture budget; the application production defaults are unchanged.
        properties.add("rowad.storage.host-reserve-bytes",()->1073741824L);
        properties.add("rowad.storage.backup-forecast-bytes",()->1073741824L);
        properties.add("ROWAD_RENDERER_JAR",()->"");properties.add("rowad.backup.command-root",()->"");properties.add("rowad.backup.command-status-manifest",()->"");
    }
    @BeforeEach void prepare(){
        DisposableDatabaseGuard.verifyEnvironmentAndServer();prefix="review55_"+UUID.randomUUID().toString().replace("-","")+"_";password="Aa1!"+UUID.randomUUID();
        manager=user("manager","SYSTEM_MANAGER");secondManager=user("second","SYSTEM_MANAGER");creator=user("creator","EMPLOYEE");cashier=user("cashier","CASHIER");technician=user("technician","TECHNICIAN");
        item=UUID.randomUUID();jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES (?,'صنف مراجعة معزول',?,'PRODUCT','قطعة',115.00,true)",item,UUID.fromString("00000000-0000-4000-8000-000000000001"));
    }
    @AfterEach void retire(){SecurityContextHolder.clearContext();DisposableDatabaseGuard.verifyEnvironmentAndServer();for(UUID id:fixtureUsers)jdbc.update("UPDATE app_user SET active=false WHERE id=?",id);}

    @Test void reviewScopeFiltersManualLinesAndProtectedAuthorization()throws Exception {
        UUID manual=create("MANUAL","80.00",0),same=create("MANUAL","115.00",0),catalog=create("CATALOG",null,10);HttpClient admin=login("manager");
        assertEquals("PENDING",summary(detail(admin,manual)).get("reviewStatus"));assertEquals(1,list(detail(admin,manual),"manualLines").size());
        var line=list(detail(admin,manual),"manualLines").getFirst();assertEquals("115.00",line.get("catalogUnitGross"));assertEquals("80.00",line.get("appliedUnitGross"));
        assertEquals("PENDING",summary(detail(admin,same)).get("reviewStatus"));assertError(get(admin,"/api/v1/order-reviews/"+catalog),404,"REVIEW_ORDER_NOT_FOUND");
        assertError(decision(admin,catalog,0,"ACCEPT",null),409,"REVIEW_NOT_REQUIRED");
        for(String state:List.of("OPEN","PENDING","ALL")){var result=object(get(admin,"/api/v1/order-reviews?state="+state+"&page=0&size=100").body());var ids=list(result,"items").stream().map(r->r.get("id")).toList();assertTrue(ids.contains(manual.toString()));assertTrue(ids.contains(same.toString()));assertFalse(ids.contains(catalog.toString()));}
        assertStatus(get(login("creator"),"/api/v1/order-reviews"),403);assertStatus(get(login("cashier"),"/api/v1/order-reviews/"+manual),403);assertStatus(get(client(),"/api/v1/order-reviews"),401);
        evidence("scope-filter-authorization",Map.of("manualEqualCatalogStillFlagged",true,"catalogDiscountExcluded",true,"manualLineReferenceAndAppliedPrices",true,"protectedAuthorizationEnforced",true));
    }
    @Test void investigationReasonAndDecisionHeadersRejectInvalidInputsWithoutWrites()throws Exception {
        UUID order=create("MANUAL","80.00",0);HttpClient admin=login("manager");String before=fingerprint(order);
        for(String reason:Arrays.asList(null,"","  \t\n "))assertError(decision(admin,order,0,"INVESTIGATE",reason),422,"REVIEW_NOTE_REQUIRED");
        for(String reason:List.of("x".repeat(2001),"unsafe\u0001"))assertError(decision(admin,order,0,"INVESTIGATE",reason),422,"REVIEW_NOTE_INVALID");
        assertError(decision(admin,order,0,"APPROVE",null),422,"REVIEW_ACTION_INVALID");
        assertError(send(admin,"POST",reviewPath(order),Map.of("action","ACCEPT"),null),400,"MALFORMED_IF_MATCH");
        assertError(decision(admin,order,99,"ACCEPT",null),409,"REVIEW_ORDER_CHANGED");
        assertError(get(admin,"/api/v1/order-reviews?state=UNKNOWN"),422,"REVIEW_STATE_INVALID");
        assertError(get(admin,"/api/v1/order-reviews?size=101"),422,"REVIEW_PAGE_INVALID");assertEquals(before,fingerprint(order));
        evidence("invalid-reason-and-command-inputs",Map.of("invalidChecks",10,"requiredInvestigationReason",true,"deniedRowsUnchanged",true,"missingIfMatchStatus",400,"staleRevisionStatus",409));
    }
    @Test void acceptInvestigateReopenHistoryChangesOnlyReviewMetadata()throws Exception {
        UUID order=create("MANUAL","80.00",0);HttpClient admin=login("manager");String commercial=commercialFingerprint(order);
        var investigated=successfulDecision(admin,order,0,"INVESTIGATE","  تحقق من السعر  ");assertEquals("تحقق من السعر",summary(investigated).get("reviewNote"));assertEquals(1,reviewVersion(order));String first=historyRows(order);
        var accepted=successfulDecision(admin,order,1,"ACCEPT",null);assertEquals("ACCEPTED",summary(accepted).get("reviewStatus"));assertEquals(2,reviewVersion(order));assertEquals(2,list(accepted,"history").size());assertHistoryPrefix(order,first);
        assertError(decision(admin,order,2,"ACCEPT",null),409,"REVIEW_ALREADY_ACCEPTED");String second=historyRows(order);
        var reopened=successfulDecision(admin,order,2,"INVESTIGATE","معلومة جديدة");assertEquals("INVESTIGATING",summary(reopened).get("reviewStatus"));assertEquals(3,list(reopened,"history").size());assertHistoryPrefix(order,second);
        assertEquals(commercial,commercialFingerprint(order));assertTrue(jdbc.queryForObject("SELECT manual_review_required FROM sales_order WHERE id=?",Boolean.class,order));
        var history=list(reopened,"history");assertEquals(List.of("INVESTIGATE","ACCEPT","INVESTIGATE"),history.stream().map(h->h.get("action")).toList());assertTrue(history.stream().allMatch(h->h.get("actorName")!=null&&h.get("createdAt")!=null));
        evidence("decision-transitions-and-history",Map.of("acceptOptionalNote",true,"investigationTrimmedReason",true,"acceptedCanReopen",true,"repeatAcceptDenied",true,"historyRows",3,"historyPrefixUnchanged",true,"commercialFinancialDocumentTaskRowsUnchanged",true,"reviewRevision",3));
    }
    @Test void editableDraftResetsReviewRevisionWithoutErasingHistory()throws Exception {
        UUID order=create("MANUAL","80.00",0);HttpClient admin=login("manager");successfulDecision(admin,order,0,"ACCEPT","تم التحقق");String first=historyRows(order);
        assertStatus(send(login("creator"),"PUT","/api/v1/orders/"+order,editBody(order,"75.00"),version(order)),200);
        var current=detail(admin,order);assertEquals("PENDING",summary(current).get("reviewStatus"));assertEquals(2,reviewVersion(order));assertEquals(List.of("RESET","ACCEPT"),list(current,"history").stream().map(h->h.get("action")).toList());assertHistoryPrefix(order,first);
        assertError(decision(admin,order,1,"ACCEPT",null),409,"REVIEW_ORDER_CHANGED");assertError(send(login("creator"),"DELETE","/api/v1/orders/"+order,null,version(order)),409,"ACTION_UNAVAILABLE");
        successfulDecision(admin,order,2,"ACCEPT",null);assertEquals("75.00",list(detail(admin,order),"manualLines").getFirst().get("appliedUnitGross"));
        evidence("draft-reset-history-and-deletion-guard",Map.of("draftEditStatus",200,"resetRevision",2,"staleOldReviewDenied",true,"historyPreserved",true,"reviewedOrderDeletionDenied",true));
    }
    @Test void financialAndTaskChangesDoNotInvalidateSeparateReviewRevision()throws Exception {
        UUID order=create("MANUAL","80.00",0);HttpClient admin=login("manager"),cash=login("cashier");assertEquals(0,reviewVersion(order));
        assertStatus(send(cash,"POST","/api/v1/orders/"+order+"/invoice",null,null),201);assertEquals(0,reviewVersion(order));
        assertStatus(send(cash,"POST","/api/v1/orders/"+order+"/payment",Map.of("amount","5.00"),null),200);assertEquals(0,reviewVersion(order));UUID task=createTask(order);assertEquals(0,reviewVersion(order));
        long before=version(order);successfulDecision(admin,order,0,"ACCEPT",null);assertEquals(before+1,version(order));assertEquals(1,reviewVersion(order));
        assertStatus(send(cash,"POST","/api/v1/orders/"+order+"/payment",Map.of("amount","75.00"),null),200);assertEquals(1,reviewVersion(order));
        successfulDecision(admin,order,1,"INVESTIGATE","تحقق بعد الدفعات");assertEquals(2,reviewVersion(order));
        assertStatus(send(admin,"POST","/api/v1/orders/"+order+"/refund",Map.of("note","تسوية معزولة"),null),200);assertEquals(2,reviewVersion(order));
        before=version(order);successfulDecision(admin,order,2,"ACCEPT","تم التحقق بعد الاسترداد");assertEquals(before+1,version(order));assertEquals(3,reviewVersion(order));
        assertEquals("CREATED",jdbc.queryForObject("SELECT status FROM production_task WHERE id=?",String.class,task));
        evidence("independent-financial-task-review-revisions",Map.of("invoicePartialPaymentTaskCreationReviewRevision",0,"fullPaymentReviewRevision",1,"refundReviewRevision",2,"postRefundDecisionReviewRevision",3,"orderVersionAdvancesIndependently",true,"taskLinkSurvives",true));
    }
    @ParameterizedTest @ValueSource(strings={"invoice","partial","paid","refunded","linked-task","completed-task"})
    void reviewMetadataCannotUnlockCommercialFields(String lock)throws Exception {
        UUID order=create("MANUAL","80.00",0);HttpClient cash=login("cashier"),admin=login("manager"),employee=login("creator");
        if(lock.equals("invoice"))assertStatus(send(cash,"POST","/api/v1/orders/"+order+"/invoice",null,null),201);
        else{assertStatus(send(cash,"POST","/api/v1/orders/"+order+"/payment",Map.of("amount",lock.equals("partial")||lock.equals("linked-task")?"5.00":"80.00"),null),200);if(lock.equals("refunded"))assertStatus(send(admin,"POST","/api/v1/orders/"+order+"/refund",Map.of("note","تحقق قفل"),null),200);if(lock.equals("linked-task"))createTask(order);if(lock.equals("completed-task")){UUID task=createTask(order);HttpClient tech=login("technician");assertStatus(send(tech,"POST","/api/v1/tasks/"+task+"/start",null,null),200);assertStatus(send(tech,"POST","/api/v1/tasks/"+task+"/complete",null,null),200);}}
        String commercial=commercialFingerprint(order);
        for(String action:List.of("INVESTIGATE","ACCEPT")){
            successfulDecision(admin,order,reviewVersion(order),action,action.equals("INVESTIGATE")?"الطلب مقفل تجارياً":null);
            String complete=fingerprint(order);assertError(send(employee,"PUT","/api/v1/orders/"+order,editBody(order,"75.00"),version(order)),409,"ACTION_UNAVAILABLE");
            try(Connection db=observer()){
                db.setAutoCommit(false);try(var statement=db.prepareStatement("UPDATE sales_order SET customer_name='تحايل',review_status='INVESTIGATING',review_note='سبب',reviewed_by=?,reviewed_at=clock_timestamp(),review_version=review_version+1,version=version+1,updated_at=clock_timestamp() WHERE id=?")){
                    statement.setObject(1,manager);statement.setObject(2,order);SQLException rejected=assertThrows(SQLException.class,()->{statement.executeUpdate();db.commit();});assertEquals("23514",rejected.getSQLState());
                }finally{db.rollback();}
            }
            assertEquals(complete,fingerprint(order));assertEquals(commercial,commercialFingerprint(order));
        }
        evidence("locked-commercial-"+lock,Map.of("lock",lock,"investigateAndAcceptStillAllowed",true,"commercialUpdateDenials",2,"combinedSqlReviewCommercialAttackDenials",2,"sqlState","23514","rowsUnchangedAfterDenials",true,"commercialFinancialDocumentTaskRowsUnchanged",true));
    }
    @ParameterizedTest @ValueSource(strings={"PENDING","INVESTIGATING"})
    void paymentAndLinkedProductionDoNotRequireReviewAcceptance(String state)throws Exception {
        UUID order=create("MANUAL","80.00",0);HttpClient admin=login("manager"),cash=login("cashier");if(state.equals("INVESTIGATING"))successfulDecision(admin,order,0,"INVESTIGATE","مراجعة جارية");
        assertStatus(send(cash,"POST","/api/v1/orders/"+order+"/payment",Map.of("amount","5.00"),null),200);UUID task=createTask(order);
        HttpClient tech=login("technician");assertStatus(send(tech,"POST","/api/v1/tasks/"+task+"/start",null,null),200);assertStatus(send(tech,"POST","/api/v1/tasks/"+task+"/complete",null,null),200);
        assertEquals(state,summary(detail(admin,order)).get("reviewStatus"));assertEquals("PARTIALLY_PAID",jdbc.queryForObject("SELECT status FROM sales_order WHERE id=?",String.class,order));assertEquals("COMPLETED",jdbc.queryForObject("SELECT status FROM production_task WHERE id=?",String.class,task));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM order_review_event WHERE order_id=? AND action='ACCEPT'",Integer.class,order));
        evidence("no-review-prerequisite-"+state,Map.of("reviewState",state,"installmentPaymentStatus",200,"taskCreationStatus",201,"taskStartStatus",200,"taskCompletionStatus",200,"acceptEvents",0,"existingPartialPaymentAndRequiredLinksPreserved",true));
    }
    @Test void runtimeCannotRewriteDeleteHistoryOrDeleteReferencedActors()throws Exception {
        UUID order=create("MANUAL","80.00",0);successfulDecision(login("manager"),order,0,"INVESTIGATE","سبب محفوظ");String before=fingerprint(order);
        List<String> states=new ArrayList<>();
        for(String command:List.of("UPDATE order_review_event SET note='changed' WHERE order_id='"+order+"'","DELETE FROM order_review_event WHERE order_id='"+order+"'","DELETE FROM app_user WHERE id='"+manager+"'")){
            try(Connection db=DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),"rowad_runtime","disposable-trust-only");var statement=db.createStatement()){
                SQLException rejected=assertThrows(SQLException.class,()->statement.executeUpdate(command));states.add(rejected.getSQLState());
            }
        }
        assertEquals(List.of("42501","42501","23503"),states);assertEquals(before,fingerprint(order));
        evidence("runtime-history-and-actor-immutability",Map.of("runtimeUpdateDeleteSqlState","42501","referencedActorDeleteSqlState","23503","historyRowsUnchanged",true));
    }
    @Test void concurrentDecisionsUseOneReviewRevisionAndAppendOneEvent()throws Exception {
        UUID order=create("MANUAL","80.00",0);HttpClient one=login("manager"),two=login("second");var accept=request(one,"POST",reviewPath(order),Map.of("action","ACCEPT"),0L);var investigate=request(two,"POST",reviewPath(order),Map.of("action","INVESTIGATE","note","تزامن"),0L);
        try(Connection blocker=observer();Connection monitor=observer();var pool=Executors.newFixedThreadPool(2)){
            blocker.setAutoCommit(false);int blockerPid;try(var statement=blocker.createStatement();var row=statement.executeQuery("SELECT pg_backend_pid()")){row.next();blockerPid=row.getInt(1);}try(var statement=blocker.prepareStatement("SELECT id FROM sales_order WHERE id=? FOR UPDATE")){statement.setObject(1,order);statement.executeQuery().close();}
            var first=pool.submit(()->one.send(accept,HttpResponse.BodyHandlers.ofByteArray()));var second=pool.submit(()->two.send(investigate,HttpResponse.BodyHandlers.ofByteArray()));List<Map<String,Object>> waiters=new ArrayList<>();
            try{long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);do{waiters.clear();try(var statement=monitor.createStatement();var rows=statement.executeQuery("SELECT pid,wait_event,pg_blocking_pids(pid)::text FROM pg_stat_activity WHERE usename='rowad_runtime' AND datname=current_database() AND state='active' AND wait_event_type='Lock' AND position('review_version FROM sales_order' in query)>0 AND position('FOR UPDATE' in query)>0")){while(rows.next())waiters.add(Map.of("pid",rows.getInt(1),"waitEvent",rows.getString(2),"blockingPids",rows.getString(3)));}if(waiters.size()==2)break;Thread.sleep(75);}while(System.nanoTime()<deadline);assertEquals(2,waiters.size());assertTrue(waiters.stream().anyMatch(w->w.get("blockingPids").toString().contains(Integer.toString(blockerPid))));}finally{blocker.commit();}
            var responses=List.of(first.get(40,TimeUnit.SECONDS),second.get(40,TimeUnit.SECONDS));assertEquals(Set.of(200,409),new HashSet<>(responses.stream().map(HttpResponse::statusCode).toList()));for(var response:responses){record("POST",reviewPath(order),response);if(response.statusCode()==409)assertError(response,409,"REVIEW_ORDER_CHANGED");}
            assertEquals(1,reviewVersion(order));assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM order_review_event WHERE order_id=?",Integer.class,order));
            UUID winningActor=responses.getFirst().statusCode()==200?manager:secondManager;String winningAction=responses.getFirst().statusCode()==200?"ACCEPT":"INVESTIGATE";
            assertEquals(winningActor,jdbc.queryForObject("SELECT actor_id FROM order_review_event WHERE order_id=?",UUID.class,order));assertEquals(winningAction,jdbc.queryForObject("SELECT action FROM order_review_event WHERE order_id=?",String.class,order));
            evidence("concurrent-review-decisions",Map.of("winningActorId",winningActor,"winningAction",winningAction,"blockerPid",blockerPid,"blockedRuntimeConnections",waiters,"statuses",responses.stream().map(HttpResponse::statusCode).toList(),"reviewRevision",1,"historyRows",1));
        }
    }

    @Test void configuredCatalogManualFlagsAndMixedQueueCounts()throws Exception {
        HttpClient admin=login("manager");
        for(String price:List.of("80.00","115.00")){
            UUID order=createConfigured(price,true);
            var current=detail(admin,order);assertEquals("PENDING",summary(current).get("reviewStatus"));
            assertEquals(1,((Number)summary(current).get("manualLineCount")).intValue());
            assertEquals(1,list(current,"manualLines").size());assertEquals(price,list(current,"manualLines").getFirst().get("appliedUnitGross"));
            assertEquals("115.00",list(current,"manualLines").getFirst().get("catalogUnitGross"));
            assertEquals("CATALOG",jdbc.queryForObject("SELECT pricing_mode FROM sales_order WHERE id=?",String.class,order));
            assertTrue(jdbc.queryForObject("SELECT manual_review_required FROM sales_order WHERE id=?",Boolean.class,order));
            var queue=object(get(admin,"/api/v1/order-reviews?state=PENDING&size=100").body());
            assertTrue(list(queue,"items").stream().anyMatch(row->row.get("id").equals(order.toString())&&((Number)row.get("manualLineCount")).intValue()==1));
            successfulDecision(admin,order,0,"ACCEPT",null);
            assertTrue(jdbc.queryForObject("SELECT manual_review_required FROM sales_order WHERE id=?",Boolean.class,order));
            var open=object(get(admin,"/api/v1/order-reviews?state=OPEN&size=100").body());assertFalse(list(open,"items").stream().anyMatch(row->row.get("id").equals(order.toString())));
            var accepted=object(get(admin,"/api/v1/order-reviews?state=ACCEPTED&size=100").body());assertTrue(list(accepted,"items").stream().anyMatch(row->row.get("id").equals(order.toString())));
        }
        UUID ordinary=createConfigured(null,false);assertError(get(admin,"/api/v1/order-reviews/"+ordinary),404,"REVIEW_ORDER_NOT_FOUND");
        assertEquals("NONE",jdbc.queryForObject("SELECT review_status FROM sales_order WHERE id=?",String.class,ordinary));
        evidence("configured-manual-flags-mixed-counts",Map.of("manualBelowAndEqualReferenceFlagged",true,"configuredCatalogModePreserved",true,"mixedManualLineCount",1,"acceptedRetainsFlag",true,"acceptedExcludedFromOpen",true,"ordinaryConfiguredCatalogExcluded",true));
    }
    @ParameterizedTest @ValueSource(strings={"PENDING","INVESTIGATING"})
    void configuredManualPaymentAndCompletedTaskPreserveReviewHistory(String state)throws Exception {
        UUID order=createConfigured("80.00",false);HttpClient admin=login("manager"),cash=login("cashier");
        if(state.equals("INVESTIGATING"))successfulDecision(admin,order,0,"INVESTIGATE","تحقيق السعر المهيأ");
        String previous=historyRows(order);long oldReview=reviewVersion(order);
        assertStatus(send(cash,"POST","/api/v1/orders/"+order+"/payment",Map.of("amount","1.00"),null),200);
        UUID task=createTask(order);HttpClient tech=login("technician");
        assertStatus(send(tech,"POST","/api/v1/tasks/"+task+"/start",null,null),200);assertStatus(send(tech,"POST","/api/v1/tasks/"+task+"/complete",null,null),200);
        assertEquals(oldReview,reviewVersion(order));assertEquals(state,summary(detail(admin,order)).get("reviewStatus"));
        assertEquals(previous,historyRows(order));assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM order_review_event WHERE order_id=? AND action='ACCEPT'",Integer.class,order));
        String commercial=commercialFingerprint(order);long globalBefore=version(order);
        var accepted=successfulDecision(admin,order,oldReview,"ACCEPT",null);
        assertEquals(oldReview+1,reviewVersion(order));assertEquals(globalBefore+1,version(order));assertHistoryPrefix(order,previous);
        assertEquals(commercial,commercialFingerprint(order));assertEquals(globalBefore+1,((Number)list(accepted,"history").getFirst().get("orderVersion")).longValue());
        assertError(send(login("creator"),"PUT","/api/v1/orders/"+order,editBody(order,"75.00"),version(order)),409,"ACTION_UNAVAILABLE");
        evidence("configured-no-review-prerequisite-"+state,Map.of("reviewStateBeforeDecision",state,"initialInstallment","1.00","acceptEventsBeforePaymentAndCompletedTask",0,"historyUnchangedByBusinessOperations",true,"completedTaskAndFinancialSnapshotsUnchangedByDecision",true,"reviewVersionBefore",oldReview,"reviewVersionAfter",oldReview+1,"globalVersionBefore",globalBefore,"globalVersionAfter",version(order),"commercialEditStillDenied",true));
    }
    private UUID createConfigured(String price,boolean mixed)throws Exception {
        var config=new LinkedHashMap<String,Object>();config.put("itemCount",1);config.put("selectedOptionIds",List.of());config.put("discountPercent",0);if(price!=null)config.put("manualUnitGross",price);
        var lines=new ArrayList<Map<String,Object>>();lines.add(Map.of("catalogItemId",item,"catalogVersion",0,"quantity","1.000","configuration",config));
        if(mixed)lines.add(Map.of("catalogItemId",item,"catalogVersion",0,"quantity","1.000","configuration",Map.of("itemCount",1,"selectedOptionIds",List.of(),"discountPercent",0)));
        var body=Map.of("customerName",prefix+"customer","customerPhone","0512345678","pricingMode","CATALOG","discountPercent",5,"items",lines);
        var response=send(login("creator"),"POST","/api/v1/orders",body,null);assertStatus(response,201);return UUID.fromString(object(response.body()).get("id").toString());
    }

    private UUID create(String mode,String gross,int discount)throws Exception {var line=new LinkedHashMap<String,Object>();line.put("catalogItemId",item);line.put("catalogVersion",0);line.put("quantity","1.000");line.put("unitPriceGross",gross);var body=Map.of("customerName",prefix+"customer","customerPhone","0512345678","pricingMode",mode,"discountPercent",discount,"items",List.of(line));var response=send(login("creator"),"POST","/api/v1/orders",body,null);assertStatus(response,201);return UUID.fromString(object(response.body()).get("id").toString());}
    private UUID createTask(UUID order)throws Exception {UUID line=jdbc.queryForObject("SELECT id FROM order_line WHERE order_id=? ORDER BY position LIMIT 1",UUID.class,order);SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(new SessionActor(creator,0),null,List.of()));UUID upload;try{upload=uploads.stage(new MockMultipartFile("file","design.pdf","application/pdf",("%PDF-1.7\n"+UUID.randomUUID()+"\n%%EOF\n").getBytes(java.nio.charset.StandardCharsets.UTF_8))).uploadId();}finally{SecurityContextHolder.clearContext();}var body=Map.of("title","مهمة مرتبطة معزولة","description","تفاصيل","conditions","شروط","attachments",List.of(Map.of("uploadId",upload,"kind","DESIGN","position",1,"orderLineId",line)),"orderId",order,"orderLineIds",List.of(line),"deliveryHours",24);var response=send(login("creator"),"POST","/api/v1/tasks",body,null);assertStatus(response,201);return UUID.fromString(object(response.body()).get("id").toString());}
    private Map<String,Object> editBody(UUID order,String price){UUID line=jdbc.queryForObject("SELECT id FROM order_line WHERE order_id=? ORDER BY position LIMIT 1",UUID.class,order);return Map.of("customerName",prefix+"customer","customerPhone","0512345678","pricingMode","MANUAL","discountPercent",0,"items",List.of(Map.of("savedLineId",line,"catalogItemId",item,"quantity","1.000","unitPriceGross",price,"refreshCatalog",false)));}
    private String reviewPath(UUID id){return "/api/v1/order-reviews/"+id+"/decision";}
    private HttpResponse<byte[]> decision(HttpClient client,UUID order,long review,String action,String note)throws Exception {var body=new LinkedHashMap<String,Object>();body.put("action",action);body.put("note",note);return send(client,"POST",reviewPath(order),body,review);}
    private Map<String,Object> successfulDecision(HttpClient client,UUID order,long review,String action,String note)throws Exception {var response=decision(client,order,review,action,note);assertStatus(response,200);assertTrue(response.headers().firstValue("cache-control").orElse("").contains("no-store"));return object(response.body());}
    private Map<String,Object> detail(HttpClient client,UUID order)throws Exception {var response=get(client,"/api/v1/order-reviews/"+order);assertStatus(response,200);return object(response.body());}
    @SuppressWarnings("unchecked") private Map<String,Object> summary(Map<String,Object> detail){return (Map<String,Object>)detail.get("order");}
    @SuppressWarnings("unchecked") private List<Map<String,Object>> list(Map<String,Object> value,String key){return (List<Map<String,Object>>)value.get(key);}
    private long reviewVersion(UUID order){return jdbc.queryForObject("SELECT review_version FROM sales_order WHERE id=?",Long.class,order);}
    private long version(UUID order){return jdbc.queryForObject("SELECT version FROM sales_order WHERE id=?",Long.class,order);}
    private String historyRows(UUID order){return jdbc.queryForObject("SELECT coalesce(jsonb_agg(to_jsonb(e) ORDER BY e.created_at,e.id),'[]'::jsonb)::text FROM order_review_event e WHERE order_id=?",String.class,order);}
    private void assertHistoryPrefix(UUID order,String earlier){var old=json.readValue(earlier,List.class);var current=json.readValue(historyRows(order),List.class);assertEquals(old,current.subList(0,old.size()));}
    private String fingerprint(UUID order){return jdbc.queryForObject("SELECT jsonb_build_object('order',(SELECT to_jsonb(o) FROM sales_order o WHERE id=?),'lines',(SELECT jsonb_agg(to_jsonb(l) ORDER BY id) FROM order_line l WHERE order_id=?),'history',(SELECT jsonb_agg(to_jsonb(e) ORDER BY id) FROM order_review_event e WHERE order_id=?))::text",String.class,order,order,order);}
    private String commercialFingerprint(UUID order){return jdbc.queryForObject("SELECT jsonb_build_object('order',(SELECT to_jsonb(o)-ARRAY['review_status','review_note','reviewed_by','reviewed_at','review_version','version','updated_at'] FROM sales_order o WHERE id=?),'lines',(SELECT jsonb_agg(to_jsonb(l) ORDER BY id) FROM order_line l WHERE order_id=?),'invoices',(SELECT jsonb_agg(to_jsonb(i) ORDER BY id) FROM invoice i WHERE order_id=?),'payments',(SELECT jsonb_agg(to_jsonb(p) ORDER BY id) FROM order_payment p WHERE order_id=?),'refunds',(SELECT jsonb_agg(to_jsonb(r) ORDER BY id) FROM order_refund r WHERE order_id=?),'receipts',(SELECT jsonb_agg(to_jsonb(r) ORDER BY id) FROM receipt r WHERE order_id=?),'taskClaims',(SELECT jsonb_agg(to_jsonb(c) ORDER BY c.order_line_id) FROM task_order_line_claim c JOIN order_line l ON l.id=c.order_line_id WHERE l.order_id=?),'tasks',(SELECT jsonb_agg(to_jsonb(t) ORDER BY t.id) FROM production_task t JOIN task_order_line link ON link.task_id=t.id JOIN order_line l ON l.id=link.order_line_id WHERE l.order_id=?))::text",String.class,order,order,order,order,order,order,order,order);}
    private UUID user(String suffix,String code){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES (?,?,?,'مستخدم مراجعة معزول',?,false)",id,prefix+suffix,prefix+suffix,passwords.hash(password.toCharArray()));jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role WHERE code=?",UUID.randomUUID(),id,code);fixtureUsers.add(id);return id;}
    private Connection observer()throws Exception{return DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),"postgres","disposable-trust-only");}
    private void evidence(String name,Map<String,Object> facts)throws Exception {var value=new LinkedHashMap<String,Object>(facts);value.put("instruction",55);value.put("name",name);value.put("state","PASS");value.put("runId",System.getenv("ROWAD_LOCKED_REVIEW_RUN_ID"));value.put("requests",requests);value.put("productionTouched",false);value.put("newApprovalPrerequisite",false);Files.writeString(root.resolve(name+".json"),json.writeValueAsString(value));}
    private void record(String method,String path,HttpResponse<byte[]> response){requests.add(Map.of("method",method,"path",path,"status",response.statusCode()));}
    private HttpClient client()throws Exception {KeyStore trust=KeyStore.getInstance("PKCS12");try(var input=Files.newInputStream(keyStore)){trust.load(input,TLS_PASSWORD.toCharArray());}var factory=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());factory.init(trust);SSLContext tls=SSLContext.getInstance("TLS");tls.init(null,factory.getTrustManagers(),null);return HttpClient.newBuilder().sslContext(tls).cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(10)).build();}
    private HttpClient login(String suffix)throws Exception {var client=client();assertStatus(send(client,"POST","/api/v1/auth/login",Map.of("username",prefix+suffix,"password",password),null),200);return client;}
    private HttpResponse<byte[]> send(HttpClient client,String method,String path,Map<String,?> body,Long version)throws Exception {var response=client.send(request(client,method,path,body,version),HttpResponse.BodyHandlers.ofByteArray());if(!path.startsWith("/api/v1/auth/"))record(method,path,response);return response;}
    private HttpRequest request(HttpClient client,String method,String path,Map<String,?> body,Long version)throws Exception {var csrf=get(client,"/api/v1/auth/csrf");assertStatus(csrf,200);var token=object(csrf.body());String base="https://127.0.0.1:"+port;var builder=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(45)).header(token.get("headerName").toString(),token.get("token").toString()).header("Origin",base).header("Idempotency-Key",UUID.randomUUID().toString()).header("Content-Type","application/json");if(version!=null)builder.header("If-Match","\""+version+"\"");return builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();}
    private HttpResponse<byte[]> get(HttpClient client,String path)throws Exception {var response=client.send(HttpRequest.newBuilder(URI.create("https://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(30)).GET().build(),HttpResponse.BodyHandlers.ofByteArray());if(!path.startsWith("/api/v1/auth/"))record("GET",path,response);return response;}
    @SuppressWarnings("unchecked") private Map<String,Object> object(byte[] bytes){return json.readValue(bytes,Map.class);}
    private void assertStatus(HttpResponse<byte[]> response,int status){assertEquals(status,response.statusCode(),()->response.statusCode()+" "+new String(response.body(),java.nio.charset.StandardCharsets.UTF_8));}
    private void assertError(HttpResponse<byte[]> response,int status,String code){assertStatus(response,status);assertEquals(code,object(response.body()).get("code"));}
}

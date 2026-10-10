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

/** Actual TLS API and runtime-role SQL commercial-lock qualification. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.junit.jupiter.api.parallel.Execution(org.junit.jupiter.api.parallel.ExecutionMode.SAME_THREAD)
@EnabledIfEnvironmentVariable(named="ROWAD_COMMERCIAL_LOCKS_RUN_ID",matches="[a-f0-9]{32}")
class CommercialLocksApiTests {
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
        DisposableDatabaseGuard.verifyEnvironmentAndServer();root=Path.of(System.getenv("ROWAD_COMMERCIAL_LOCKS_ROOT")).toRealPath();
        assertEquals(Path.of("C:/RowadBuildCache/disposable/commercial-locks").toRealPath(),root.getParent());
        assertEquals(root.resolve("cluster"),Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath());
        assertEquals(System.getenv("ROWAD_COMMERCIAL_LOCKS_RUN_ID"),Files.readString(root.resolve("ROWAD_FRESH_MIGRATION.marker")).trim());
        Files.createDirectories(root.resolve("database-evidence/commercial-locks"));
        keyStore=root.resolve("loopback.p12").toRealPath();
        properties.add("server.ssl.enabled",()->true);properties.add("server.ssl.key-store",()->keyStore.toUri().toString());
        properties.add("server.ssl.key-store-type",()->"PKCS12");properties.add("server.ssl.key-store-password",()->TLS_PASSWORD);
        properties.add("spring.datasource.hikari.maximum-pool-size",()->8);
        properties.add("ROWAD_RENDERER_JAR",()->"");properties.add("rowad.backup.command-root",()->"");properties.add("rowad.backup.command-status-manifest",()->"");
    }
    @BeforeEach void prepare(){
        DisposableDatabaseGuard.verifyEnvironmentAndServer();prefix="commercial38_"+UUID.randomUUID().toString().replace("-","")+"_";password="Aa1!"+UUID.randomUUID();
        manager=user("manager","SYSTEM_MANAGER");secondManager=user("second","SYSTEM_MANAGER");creator=user("creator","EMPLOYEE");cashier=user("cashier","CASHIER");technician=user("technician","TECHNICIAN");
        item=UUID.randomUUID();jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES (?,'صنف مراجعة معزول',?,'PRODUCT','قطعة',115.00,true)",item,UUID.fromString("00000000-0000-4000-8000-000000000001"));
    }
    @AfterEach void retire(){SecurityContextHolder.clearContext();DisposableDatabaseGuard.verifyEnvironmentAndServer();for(UUID id:fixtureUsers)jdbc.update("UPDATE app_user SET active=false WHERE id=?",id);}


    private final List<Map<String,Object>> sqlAttempts=new ArrayList<>();
    private void payment(HttpClient cash,UUID order,String amount)throws Exception {
        assertStatus(send(cash,"POST","/api/v1/orders/"+order+"/payment",Map.of("amount",amount),null),200);
    }
    private String all(UUID order) {
        return jdbc.queryForObject("SELECT jsonb_build_object('commercial',CAST(? AS jsonb),'review',(SELECT jsonb_build_object('status',review_status,'note',review_note,'actor',reviewed_by,'at',reviewed_at,'revision',review_version,'version',version,'updatedAt',updated_at) FROM sales_order WHERE id=?),'history',(SELECT coalesce(jsonb_agg(to_jsonb(e) ORDER BY e.id),'[]'::jsonb) FROM order_review_event e WHERE order_id=?),'events',(SELECT coalesce(jsonb_agg(to_jsonb(e) ORDER BY e.event_id),'[]'::jsonb) FROM domain_event e WHERE entity_id=?))::text",String.class,commercialFingerprint(order),order,order,order);
    }
    private void state(String name,UUID order,Map<String,Object> facts)throws Exception {
        var value=new LinkedHashMap<String,Object>(facts);value.put("instruction",38);value.put("name",name);
        value.put("orderId",order);value.put("requests",requests);value.put("sqlAttempts",sqlAttempts);
        value.put("snapshot",json.readValue(all(order),Map.class));value.put("runId",System.getenv("ROWAD_COMMERCIAL_LOCKS_RUN_ID"));
        value.put("productionTouched",false);Files.writeString(root.resolve("database-evidence/commercial-locks/"+name+".json"),json.writeValueAsString(value));
    }
    private Connection runtime()throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        return DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),"rowad_runtime","disposable-trust-only");
    }
    private String reviewSql(UUID order) {
        return "UPDATE sales_order SET review_status='INVESTIGATING',review_note='SQL isolated review',reviewed_by='"+manager+"',reviewed_at=clock_timestamp(),review_version=review_version+1,version=version+1,updated_at=clock_timestamp() WHERE id='"+order+"'";
    }
    private void rejected(UUID order,String sql,String expectedState,boolean reviewFirst)throws Exception {
        String before=all(order);int priorReviewWrites=0;
        try(var db=runtime();var statement=db.createStatement()) {
            db.setAutoCommit(false);
            try {
                if(reviewFirst) {priorReviewWrites=statement.executeUpdate(reviewSql(order));assertEquals(1,priorReviewWrites);}
                SQLException error=assertThrows(SQLException.class,()->{statement.executeUpdate(sql);db.commit();});
                assertEquals(expectedState,error.getSQLState(),sql);
                sqlAttempts.add(Map.of("sql",sql,"sqlState",error.getSQLState(),"message",error.getMessage(),"runtimeUser","rowad_runtime","precedingReviewWrites",priorReviewWrites,"result","REJECTED"));
            } finally {db.rollback();}
        }
        assertEquals(before,all(order),sql);
    }
    private String insertLineClone(UUID order) {
        var names=jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_schema='public' AND table_name='order_line' AND is_generated='NEVER' ORDER BY ordinal_position",String.class);
        assertTrue(names.stream().allMatch(n->n.matches("[a-z_]+")));
        var values=names.stream().map(n->n.equals("id")?"'"+UUID.randomUUID()+"'::uuid":n.equals("position")?"2":n).toList();
        return "INSERT INTO order_line ("+String.join(",",names)+") SELECT "+String.join(",",values)+" FROM order_line WHERE order_id='"+order+"' ORDER BY position LIMIT 1";
    }
    @ParameterizedTest @ValueSource(strings={"legacy-issued","one-cent","several-installments","fully-paid-installments","refunded-installments","claim-tombstone"})
    void databaseAndApiLocksKeepAllCommercialContentFrozen(String lock)throws Exception {
        UUID order=create("MANUAL","80.00",0);HttpClient cash=login("cashier"),employee=login("creator"),admin=login("manager");UUID deletedTask=null;
        if(lock.equals("legacy-issued")) {
            assertStatus(send(cash,"POST","/api/v1/orders/"+order+"/invoice",null,null),201);
            assertEquals("PENDING_PAYMENT",jdbc.queryForObject("SELECT status FROM sales_order WHERE id=?",String.class,order));
            assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM order_payment WHERE order_id=?",Integer.class,order));
            assertNotNull(jdbc.queryForObject("SELECT invoice_id FROM sales_order WHERE id=?",UUID.class,order));
        } else {
            payment(cash,order,lock.equals("claim-tombstone")?"5.00":"0.01");
            if(lock.equals("several-installments")){payment(cash,order,"5.00");payment(cash,order,"6.00");}
            if(lock.equals("fully-paid-installments")||lock.equals("refunded-installments"))payment(cash,order,"79.99");
            if(lock.equals("refunded-installments"))assertStatus(send(admin,"POST","/api/v1/orders/"+order+"/refund",Map.of("note","Isolated full installment refund"),null),200);
            if(lock.equals("claim-tombstone")) {
                deletedTask=createTask(order);assertStatus(send(employee,"DELETE","/api/v1/tasks/"+deletedTask,null,0L),204);
                assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM production_task WHERE id=?",Integer.class,deletedTask));
                assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM task_order_line t JOIN order_line l ON l.id=t.order_line_id WHERE l.order_id=?",Integer.class,order));
                assertEquals(deletedTask,jdbc.queryForObject("SELECT first_task_id FROM task_order_line_claim c JOIN order_line l ON l.id=c.order_line_id WHERE l.order_id=?",UUID.class,order));
            }
            String before=all(order);assertStatus(send(cash,"POST","/api/v1/orders/"+order+"/invoice",null,null),409);assertEquals(before,all(order));
        }
        String commercial=commercialFingerprint(order);state("lock-"+lock+"-before",order,Map.of("state","BEFORE","lock",lock));
        for(String action:List.of("INVESTIGATE","ACCEPT")) {
            String oldHistory=historyRows(order);long oldVersion=version(order),oldReview=reviewVersion(order);
            successfulDecision(admin,order,oldReview,action,action.equals("INVESTIGATE")?"Investigate saved commercial content":null);
            assertEquals(oldVersion+1,version(order));assertEquals(oldReview+1,reviewVersion(order));assertHistoryPrefix(order,oldHistory);
            assertEquals(commercial,commercialFingerprint(order));
            for(String change:List.of("customer","phone","price","quantity","note","add","remove")) {
                var body=new LinkedHashMap<String,Object>(editBody(order,"80.00"));
                @SuppressWarnings("unchecked") var original=new LinkedHashMap<String,Object>(((List<Map<String,Object>>)body.get("items")).getFirst());
                switch(change) {
                    case "customer"->body.put("customerName","Changed customer");
                    case "phone"->body.put("customerPhone","0511111111");
                    case "price"->original.put("unitPriceGross","75.00");
                    case "quantity"->original.put("quantity","2.000");
                    case "note"->original.put("note","Changed line contents");
                    default->{}
                }
                body.put("items",List.of(original));
                if(change.equals("add")){var added=new LinkedHashMap<String,Object>(original);added.remove("savedLineId");added.put("catalogVersion",0);body.put("items",List.of(original,added));}
                if(change.equals("remove")){var replacement=new LinkedHashMap<String,Object>(original);replacement.remove("savedLineId");replacement.put("catalogVersion",0);body.put("items",List.of(replacement));}
                String before=all(order);assertError(send(employee,"PUT","/api/v1/orders/"+order,body,version(order)),409,"ACTION_UNAVAILABLE");assertEquals(before,all(order));
            }
            String before=all(order);assertError(send(employee,"DELETE","/api/v1/orders/"+order,null,version(order)),409,"ACTION_UNAVAILABLE");assertEquals(before,all(order));
            for(var extra:Map.<String,Object>of("customerName","Forged customer","unitPriceGross","75.00","items",List.of(Map.of("note","Forged contents"))).entrySet()) {
                var attack=new LinkedHashMap<String,Object>();attack.put("action","INVESTIGATE");attack.put("note","Valid review reason");attack.put(extra.getKey(),extra.getValue());
                assertStatus(send(admin,"POST",reviewPath(order),attack,reviewVersion(order)),400);assertEquals(before,all(order));
            }
        }
        for(String assignment:List.of("customer_name='Changed customer'","customer_phone='0511111111'","buyer_city='Changed city'","gross_total=gross_total+1,net_amount=net_amount+1,total_before_discount=total_before_discount+1")) {
            rejected(order,"UPDATE sales_order SET "+assignment+" WHERE id='"+order+"'","23514",false);
            String combined=reviewSql(order).replace(" SET "," SET "+assignment+",");rejected(order,combined,"23514",false);
        }
        for(String assignment:List.of("note='Changed line contents'","name_snapshot='Changed product'","quantity=2.000","applied_unit_price_gross=75.00","selected_option_labels='Changed specification'"))
            rejected(order,"UPDATE order_line SET "+assignment+" WHERE order_id='"+order+"'","23514",false);
        rejected(order,"DELETE FROM order_line WHERE order_id='"+order+"'","23514",false);
        rejected(order,insertLineClone(order),"23514",false);
        rejected(order,"DELETE FROM sales_order WHERE id='"+order+"'","23514",false);
        rejected(order,"UPDATE order_line SET note='Review-side line attack' WHERE order_id='"+order+"'","23514",true);
        rejected(order,"DELETE FROM order_line WHERE order_id='"+order+"'","23514",true);
        if(lock.equals("claim-tombstone")) {
            String before=all(order);assertError(send(employee,"POST","/api/v1/tasks",taskBody(order),null),409,"TASK_ORDER_ITEM_UNAVAILABLE");assertEquals(before,all(order));
            rejected(order,"UPDATE task_order_line_claim SET first_task_id='"+UUID.randomUUID()+"' WHERE order_line_id IN (SELECT id FROM order_line WHERE order_id='"+order+"')","42501",false);
            rejected(order,"DELETE FROM task_order_line_claim WHERE order_line_id IN (SELECT id FROM order_line WHERE order_id='"+order+"')","42501",false);
            assertTrue(sqlAttempts.stream().anyMatch(a->a.get("message").toString().contains("was claimed")));
        }
        assertEquals(commercial,commercialFingerprint(order));
        var facts=new LinkedHashMap<String,Object>();facts.put("state","PASS");facts.put("lock",lock);facts.put("deletedTaskId",deletedTask);facts.put("commercialFingerprintBefore",json.readValue(commercial,Map.class));
        facts.put("reviewDecisions",2);facts.put("apiCommercialEditDenials",14);facts.put("apiDeletionDenials",2);facts.put("reviewSmugglingDenials",6);facts.put("sqlDenials",sqlAttempts.size());facts.put("reviewOnlyWritesRolledBackWithDeniedLineEdits",2);
        state("lock-"+lock+"-after",order,facts);
    }
    @Test void reviewHistoryBlocksDeletionButKeepsEligibleDraftEditing()throws Exception {
        UUID order=create("MANUAL","80.00",0);HttpClient admin=login("manager"),employee=login("creator");String commercial=commercialFingerprint(order);
        successfulDecision(admin,order,0,"ACCEPT","Saved immutable decision");assertEquals(commercial,commercialFingerprint(order));String first=historyRows(order);
        String before=all(order);assertError(send(employee,"DELETE","/api/v1/orders/"+order,null,version(order)),409,"ACTION_UNAVAILABLE");assertEquals(before,all(order));
        rejected(order,"DELETE FROM sales_order WHERE id='"+order+"'","23503",false);
        rejected(order,"UPDATE order_review_event SET note='Forged history' WHERE order_id='"+order+"'","42501",false);
        rejected(order,"DELETE FROM order_review_event WHERE order_id='"+order+"'","42501",false);
        assertStatus(send(employee,"PUT","/api/v1/orders/"+order,editBody(order,"75.00"),version(order)),200);
        assertHistoryPrefix(order,first);assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM order_review_event WHERE order_id=?",Integer.class,order));
        assertEquals(new BigDecimal("75.00"),jdbc.queryForObject("SELECT gross_total FROM sales_order WHERE id=?",BigDecimal.class,order));
        assertEquals("PENDING_PAYMENT",jdbc.queryForObject("SELECT status FROM sales_order WHERE id=?",String.class,order));assertEquals("PENDING",jdbc.queryForObject("SELECT review_status FROM sales_order WHERE id=?",String.class,order));
        state("review-history-draft",order,Map.of("state","PASS","reviewedDraftEditStatus",200,"deleteStatus",409,"historyRetained",true,"resetEventAppended",true));
    }
    @Test void pendingReviewMetadataAlonePreservesCommercialContent()throws Exception {
        UUID order=create("MANUAL","80.00",0);String commercial=commercialFingerprint(order);HttpClient admin=login("manager");
        successfulDecision(admin,order,0,"INVESTIGATE","Initial pending review");successfulDecision(admin,order,1,"ACCEPT",null);
        String previousHistory=historyRows(order);
        try(var db=runtime();var statement=db.createStatement()) {
            db.setAutoCommit(false);
            statement.executeUpdate(reviewSql(order));
            statement.executeUpdate("INSERT INTO order_review_event(id,order_id,actor_id,action,note,order_version) SELECT '"+UUID.randomUUID()+"',id,'"+manager+"','INVESTIGATE','SQL isolated review',version FROM sales_order WHERE id='"+order+"'");
            db.commit();
        }
        assertHistoryPrefix(order,previousHistory);assertEquals(3,reviewVersion(order));
        assertEquals(commercial,commercialFingerprint(order));assertEquals("PENDING_PAYMENT",jdbc.queryForObject("SELECT status FROM sales_order WHERE id=?",String.class,order));
        state("pending-review-only",order,Map.of("state","PASS","reviewDecisions",2,"runtimeReviewMetadataCommit",1,"reviewRevision",3,"commercialUnchanged",true,"reviewDoesNotRecordPayment",true));
    }
    @ParameterizedTest @ValueSource(strings={"customer","billing","line-note","price"})
    void recordingAnInstallmentMustFreezeCommercialDataBeforePendingStateTransition(String attack)throws Exception {
        UUID order=create("MANUAL","80.00",0);UUID payment=UUID.randomUUID(),receipt=UUID.randomUUID();
        state("recorded-installment-"+attack+"-before",order,Map.of("state","BEFORE","attack",attack));boolean denied=false;String errorState="";
        try(var db=runtime();var s=db.createStatement()) {
            db.setAutoCommit(false);
            s.executeUpdate("INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,net_amount,vat_amount,gross_amount) VALUES('"+payment+"','"+order+"','"+cashier+"',CURRENT_TIMESTAMP,0.01,0.00,0.01)");
            s.executeUpdate("INSERT INTO receipt(id,payment_id,order_id,number_value,issued_by,issued_at,snapshot_json,snapshot_html,template_version) VALUES('"+receipt+"','"+payment+"','"+order+"',nextval('receipt_number_seq'),'"+cashier+"',CURRENT_TIMESTAMP,'{\"qualification\":\"recorded-installment-ordering\",\"gross\":\"0.01\"}','Internal isolated receipt fixture','commercial-lock-fixture')");
            try {
                switch(attack) {
                    case "customer"->s.executeUpdate("UPDATE sales_order SET customer_name='Edited after recorded installment' WHERE id='"+order+"'");
                    case "billing"->s.executeUpdate("UPDATE sales_order SET buyer_city='Edited after recorded installment' WHERE id='"+order+"'");
                    case "line-note"->s.executeUpdate("UPDATE order_line SET note='Edited after recorded installment' WHERE order_id='"+order+"'");
                    case "price"->{s.executeUpdate("UPDATE order_line SET applied_unit_price_gross=81.00,gross_before_discount=81.00,net_amount=70.43,vat_amount=10.57,gross_after_discount=81.00 WHERE order_id='"+order+"'");s.executeUpdate("UPDATE sales_order SET total_before_discount=81.00,net_amount=70.43,vat_amount=10.57,gross_total=81.00 WHERE id='"+order+"'");}
                }
                s.executeUpdate("UPDATE sales_order SET status='PARTIALLY_PAID',version=version+1,updated_at=clock_timestamp() WHERE id='"+order+"'");db.commit();
            } catch(SQLException rejected) {denied=true;errorState=rejected.getSQLState();db.rollback();}
        }
        var facts=new LinkedHashMap<String,Object>();facts.put("state",denied?"PASS":"FAIL");facts.put("attack",attack);facts.put("runtimeUser","rowad_runtime");facts.put("blocked",denied);facts.put("sqlState",errorState);facts.put("paymentId",payment);facts.put("receiptId",receipt);
        facts.put("statementOrder",List.of("INSERT installment","INSERT linked receipt","EDIT commercial while still PENDING_PAYMENT","TRANSITION PARTIALLY_PAID","COMMIT"));
        state("recorded-installment-"+attack+"-after",order,facts);
        assertTrue(denied,"Runtime SQL committed a commercial rewrite after recording an installment: "+attack);
        assertEquals("23514",errorState);
    }
    private UUID create(String mode,String gross,int discount)throws Exception {var line=new LinkedHashMap<String,Object>();line.put("catalogItemId",item);line.put("catalogVersion",0);line.put("quantity","1.000");line.put("unitPriceGross",gross);var body=Map.of("customerName",prefix+"customer","customerPhone","0512345678","pricingMode",mode,"discountPercent",discount,"items",List.of(line));var response=send(login("creator"),"POST","/api/v1/orders",body,null);assertStatus(response,201);return UUID.fromString(object(response.body()).get("id").toString());}
    private Map<String,Object> taskBody(UUID order)throws Exception {UUID line=jdbc.queryForObject("SELECT id FROM order_line WHERE order_id=? ORDER BY position LIMIT 1",UUID.class,order);SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(new SessionActor(creator,0),null,List.of()));UUID upload;try{upload=uploads.stage(new MockMultipartFile("file","design.pdf","application/pdf",("%PDF-1.7\n"+UUID.randomUUID()+"\n%%EOF\n").getBytes(java.nio.charset.StandardCharsets.UTF_8))).uploadId();}finally{SecurityContextHolder.clearContext();}return Map.of("title","مهمة مرتبطة معزولة","description","تفاصيل","conditions","شروط","attachments",List.of(Map.of("uploadId",upload,"kind","DESIGN","position",1,"orderLineId",line)),"orderId",order,"orderLineIds",List.of(line),"deliveryHours",24);}
    private UUID createTask(UUID order)throws Exception {var response=send(login("creator"),"POST","/api/v1/tasks",taskBody(order),null);assertStatus(response,201);return UUID.fromString(object(response.body()).get("id").toString());}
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
    private void evidence(String name,Map<String,Object> facts)throws Exception {var value=new LinkedHashMap<String,Object>(facts);value.put("instruction",22);value.put("name",name);value.put("state","PASS");value.put("runId",System.getenv("ROWAD_COMMERCIAL_LOCKS_RUN_ID"));value.put("requests",requests);value.put("productionTouched",false);value.put("newApprovalPrerequisite",false);Files.writeString(root.resolve(name+".json"),json.writeValueAsString(value));}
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

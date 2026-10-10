package com.rowad.reporting;

import com.rowad.testing.DisposableDatabaseGuard;
import com.rowad.identity.SessionActor;
import com.rowad.complaints.ComplaintService;
import com.rowad.payments.FinancialEventQuery;
import com.rowad.shared.api.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.time.*;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.*;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.test.context.*;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Current business guards and measured source queries at an agreed synthetic scale. */
@SpringBootTest
@ActiveProfiles("test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@Execution(ExecutionMode.SAME_THREAD)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIfEnvironmentVariable(named="ROWAD_PRODUCTION_SCALE_RUN_ID",matches="[a-f0-9]{32}")
class ProductionScaleIntegrityTests {
    private static Path root;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired ReportPeriodResolver periods;
    @Autowired ReportReadService reports;
    @Autowired FinancialEventQuery finances;
    @Autowired ReportController reportController;
    private boolean ready;
    // SQL md5(text)::uuid and nameUUIDFromBytes use different UUID version bits.
    // Fixture identities intentionally use the exact SQL md5 bytes, without rewriting bits.
    private static UUID sqlId(String kind,int n)throws Exception {
        byte[] hash=MessageDigest.getInstance("MD5").digest(("scale40-"+kind+"-"+n).getBytes(StandardCharsets.UTF_8));
        var b=java.nio.ByteBuffer.wrap(hash);return new UUID(b.getLong(),b.getLong());
    }
    @DynamicPropertySource static void owned(DynamicPropertyRegistry props)throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();root=Path.of(System.getenv("ROWAD_PRODUCTION_SCALE_ROOT")).toRealPath();
        assertEquals(Path.of("C:/RowadBuildCache/disposable/production-scale-integrity").toRealPath(),root.getParent());
        assertEquals(root.resolve("cluster"),Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath());
        assertEquals(System.getenv("ROWAD_PRODUCTION_SCALE_RUN_ID"),Files.readString(root.resolve("ROWAD_FRESH_MIGRATION.marker")).trim());
        Files.createDirectories(root.resolve("database-evidence/production-scale-integrity"));
        props.add("ROWAD_RENDERER_JAR",()->"");props.add("rowad.backup.command-root",()->"");props.add("rowad.backup.command-status-manifest",()->"");
    }
    private Connection db(String user)throws Exception {DisposableDatabaseGuard.verifyEnvironmentAndServer();assertTrue(List.of("rowad_runtime","rowad_migrator").contains(user));return DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),user,"disposable-trust-only");}
    private static void sql(Connection c,String text)throws Exception {try(var s=c.createStatement()){s.setQueryTimeout(300);s.execute(text);}}
    private static String scalar(Connection c,String text)throws Exception {try(var s=c.createStatement();var rs=s.executeQuery(text)){assertTrue(rs.next());return rs.getString(1);}}
    private static Map<String,Object> facts(Object... pairs){var result=new LinkedHashMap<String,Object>();for(int i=0;i<pairs.length;i+=2)result.put((String)pairs[i],pairs[i+1]);return result;}
    private void save(String name,Map<String,?> facts)throws Exception {var value=new LinkedHashMap<String,Object>(facts);value.put("instruction",40);value.put("state","PASS");value.put("runId",System.getenv("ROWAD_PRODUCTION_SCALE_RUN_ID"));value.put("productionTouched",false);Files.writeString(root.resolve("database-evidence/production-scale-integrity/"+name+"-case.json"),json.writeValueAsString(value));}
    private Map<String,Object> counts(){return jdbc.queryForMap("SELECT (SELECT count(*) FROM sales_order) orders,(SELECT count(*) FROM order_line) lines,(SELECT count(*) FROM production_task) tasks,(SELECT count(*) FROM invoice) invoices,(SELECT count(*) FROM order_payment) payments,(SELECT count(*) FROM receipt) receipts,(SELECT count(*) FROM order_refund) refunds,(SELECT count(*) FROM order_review_event) reviews,(SELECT count(*) FROM complaint) complaints,(SELECT count(*) FROM task_order_line_claim) claims");}

    @Test @Order(1) void seedAgreedProductionSizedPlanningDatasetWithAllGuardsEnabled()throws Exception {
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM sales_order",Integer.class));long started=System.nanoTime();
        try(var c=db("rowad_runtime")){
            c.setAutoCommit(false);sql(c,"SET TIME ZONE 'UTC'");
            for(int n=1;n<=224;n++)if(n<=100||n>=201){String username="scale40_user_"+n;String role=n==201||n==202?"SYSTEM_MANAGER":n>=203&&n<=212?"TECHNICIAN":n>=213&&n<=222?"CASHIER":"EMPLOYEE";
                sql(c,"INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES('"+sqlId("user",n)+"','"+username+"','"+username+"','Ã™â€¦Ã˜Â³Ã˜ÂªÃ˜Â®Ã˜Â¯Ã™â€¦ Ã˜ÂªÃ˜Â­Ã™â€šÃ™â€š Ã˜Â§Ã™â€žÃ˜Â­Ã˜Â¬Ã™â€¦','synthetic-not-a-login-credential',false)");
                sql(c,"INSERT INTO user_role(id,user_id,role_id) SELECT '"+sqlId("membership",n)+"','"+sqlId("user",n)+"',id FROM app_role WHERE code='"+role+"'");
                if(n<=100){sql(c,"INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES('"+sqlId("item",n)+"','Scale item "+n+"','00000000-0000-4000-8000-000000000001','PRODUCT','Ã™â€šÃ˜Â·Ã˜Â¹Ã˜Â©',"+new BigDecimal(n).multiply(new BigDecimal("1.15"))+",true)");
                    UUID file=sqlId("file",n);byte[] bytes=("%PDF-1.7\nScale design "+n+"\n%%EOF\n").getBytes(StandardCharsets.UTF_8);Path blob=root.resolve("uploads/final/"+file+"/blob");Files.createDirectories(blob.getParent());Files.write(blob,bytes);
                    sql(c,"INSERT INTO file_object(id,storage_key,original_name,byte_size,mime_classification,sha256,uploader_id,verified_at) VALUES('"+file+"','"+file+"','scale-design.pdf',"+bytes.length+",'application/pdf','"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))+"','"+sqlId("user",n)+"',CURRENT_TIMESTAMP)");
                }
            }c.commit();
            sql(c,"CREATE TEMP TABLE scale_batch(n bigint,id uuid,line_a uuid,line_b uuid,creator uuid,item uuid,qty numeric(12,3),unit numeric(16,2),g numeric(16,2),net numeric(16,2),at timestamptz) ON COMMIT DELETE ROWS");c.commit();
            String script;try(var in=getClass().getResourceAsStream("/qualification/production-scale-batch.sql")){assertNotNull(in);script=new String(in.readAllBytes(),StandardCharsets.UTF_8);}
            for(int first=1;first<=100000;first+=1000){sql(c,script.replace("@FIRST@",""+first).replace("@LAST@",""+(first+999)));c.commit();
                Files.writeString(root.resolve("seed-progress.json"),json.writeValueAsString(Map.of("state","RUNNING","ordersCommitted",first+999,"targetOrders",100000,"batchSize",1000,"elapsedSeconds",(System.nanoTime()-started)/1e9,"triggersDisabled",false)));
            }
        }
        try(var c=db("rowad_migrator")){sql(c,"ANALYZE");}
        Map<String,Object> expected=Map.of("orders",100000L,"lines",200000L,"tasks",50000L,"invoices",56250L,"payments",125000L,"receipts",125000L,"refunds",25000L,"reviews",10000L,"complaints",10000L,"claims",50000L);
        var actual=counts();for(var e:expected.entrySet())assertEquals(((Number)e.getValue()).longValue(),((Number)actual.get(e.getKey())).longValue(),e.getKey());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM pg_trigger WHERE NOT tgisinternal AND tgrelid IN(SELECT oid FROM pg_class WHERE relnamespace='public'::regnamespace) AND tgenabled<>'O'",Integer.class));
        var orderStates=jdbc.queryForList("SELECT status,count(*) count FROM sales_order GROUP BY status ORDER BY status");
        var taskStates=jdbc.queryForList("SELECT status,count(*) count FROM production_task GROUP BY status ORDER BY status");
        ready=true;save("seed",facts("counts",actual,"orderStates",orderStates,"taskStates",taskStates,"elapsedSeconds",(System.nanoTime()-started)/1e9,"orderCreationRange",jdbc.queryForMap("SELECT min(created_at)::text first,max(created_at)::text last FROM sales_order"),"recentMonthSkewPercent",20,"linesPerOrder",2,"sharedDesignFiles",100,"allTriggersEnabled",true,"runtimeSeedUser","rowad_runtime","syntheticPlanningBaseline",true));
    }

    private void boundaryOrder(Connection c,String tag,int n,Instant at,boolean refund)throws Exception {
        UUID order=sqlId(tag+"order",n),line=sqlId(tag+"line",n),payment=sqlId(tag+"pay",n),receipt=sqlId(tag+"receipt",n),invoice=sqlId(tag+"invoice",n);
        UUID creator=sqlId("user",refund?224:223),item=sqlId("item",1),cashier=sqlId("user",213);Instant created=refund?at.minusSeconds(7200):at,paid=refund?at.minusSeconds(3600):at;
        sql(c,"INSERT INTO sales_order(id,number_value,created_by,customer_name,customer_phone,pricing_mode,total_before_discount,discount_amount,net_amount,vat_amount,gross_total,created_at,updated_at) VALUES('"+order+"',nextval('order_number_seq'),'"+creator+"','Boundary fixture','0500000000','CATALOG',1,0,0.87,0.13,1,'"+created+"','"+created+"')");
        sql(c,"INSERT INTO order_line(id,order_id,position,catalog_item_id,category_id,category_code_snapshot,category_name_snapshot,kind_snapshot,name_snapshot,unit_snapshot,catalog_price_gross_snapshot,applied_unit_price_gross,quantity,vat_rate_pct,gross_before_discount,discount_amount,net_amount,vat_amount,gross_after_discount) VALUES('"+line+"','"+order+"',1,'"+item+"','00000000-0000-4000-8000-000000000001','PRINTING','Ã˜Â§Ã™â€žÃ˜Â·Ã˜Â¨Ã˜Â§Ã˜Â¹Ã˜Â©','PRODUCT','Boundary item','Ã™â€šÃ˜Â·Ã˜Â¹Ã˜Â©',1,1,1,15,1,0,0.87,0.13,1)");
        sql(c,"INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,snapshot_json,snapshot_html,template_version) VALUES('"+invoice+"','"+order+"',nextval('invoice_number_seq'),'"+creator+"','"+created+"','{}','Internal boundary fixture','scale40-fixture')");sql(c,"UPDATE sales_order SET invoice_id='"+invoice+"' WHERE id='"+order+"'");
        sql(c,"INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,net_amount,vat_amount,gross_amount) VALUES('"+payment+"','"+order+"','"+cashier+"','"+paid+"',0.87,0.13,1)");
        sql(c,"INSERT INTO receipt(id,payment_id,order_id,invoice_id,number_value,issued_by,issued_at,snapshot_json,snapshot_html,template_version) VALUES('"+receipt+"','"+payment+"','"+order+"','"+invoice+"',nextval('receipt_number_seq'),'"+cashier+"','"+paid+"','{}','Internal boundary fixture','scale40-fixture')");sql(c,"UPDATE sales_order SET status='PAID',version=version+1 WHERE id='"+order+"'");
        if(refund){sql(c,"INSERT INTO order_refund(id,order_id,payment_id,confirmed_by,refunded_at,net_amount,vat_amount,gross_amount) VALUES('"+sqlId(tag+"refund",n)+"','"+order+"','"+payment+"','"+sqlId("user",201)+"','"+at+"',0.87,0.13,1)");sql(c,"UPDATE sales_order SET status='REFUNDED',version=version+1 WHERE id='"+order+"'");}
        else {UUID task=sqlId(tag+"task",n);sql(c,"INSERT INTO production_task(id,number_value,created_by,title,created_at,updated_at) VALUES('"+task+"',nextval('task_number_seq'),'"+creator+"','Boundary task','"+at+"','"+at+"')");
            // A design belongs to its original uploader; retain both FK identities.
            UUID file=sqlId(tag+"file",n);byte[] bytes=("%PDF-1.7\nBoundary "+file+"\n%%EOF\n").getBytes(StandardCharsets.UTF_8);Path blob=root.resolve("uploads/final/"+file+"/blob");Files.createDirectories(blob.getParent());Files.write(blob,bytes);
            sql(c,"INSERT INTO file_object(id,storage_key,original_name,byte_size,mime_classification,sha256,uploader_id,created_at,verified_at) VALUES('"+file+"','"+file+"','boundary.pdf',"+bytes.length+",'application/pdf','"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))+"','"+creator+"','"+at+"','"+at+"')");
            sql(c,"INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position) VALUES('"+task+"','"+file+"','"+creator+"','DESIGN',1)");sql(c,"INSERT INTO task_order_line(task_id,order_line_id,position) VALUES('"+task+"','"+line+"',1)");
            sql(c,"UPDATE production_task SET status='IN_PROGRESS',assigned_technician_id='"+sqlId("user",203)+"',started_at='"+at+"',version=version+1 WHERE id='"+task+"'");sql(c,"UPDATE production_task SET status='COMPLETED',ended_at='"+at+"',version=version+1 WHERE id='"+task+"'");
            sql(c,"INSERT INTO complaint(id,submitted_by,anonymous,type_code,title,body,created_at) VALUES('"+sqlId(tag+"complaint",n)+"','"+creator+"',false,'OTHER','Boundary "+tag+"','Boundary date fixture','"+at+"')");
        }
    }

    @ParameterizedTest @ValueSource(strings={"2026-01-01","2024-02-29","2026-10-01"}) @Order(2)
    void riyadhDayMonthYearAndLeapBoundariesPersistAsUtcInstants(String text)throws Exception {
        assertTrue(ready);LocalDate day=LocalDate.parse(text);var period=periods.resolve(ReportType.ORDER_REGISTER,ReportPeriodResolver.DateBasis.CREATION,day,day);
        Instant start=day.minusDays(1).atTime(21,0).toInstant(ZoneOffset.UTC),end=day.atTime(21,0).toInstant(ZoneOffset.UTC);assertEquals(start,period.startInclusive());assertEquals(end,period.endExclusive());
        List<Instant> at=List.of(start.minusNanos(1000),start,start.plusNanos(1000),end.minusNanos(1000),end,end.plusNanos(1000));String tag="boundary"+text.replace("-","")+"-";
        try(var c=db("rowad_runtime")){c.setAutoCommit(false);sql(c,"SET TIME ZONE 'UTC'");for(int n=0;n<6;n++){boundaryOrder(c,tag,n,at.get(n),false);boundaryOrder(c,tag+"r",n,at.get(n),true);}c.commit();
            for(String zone:List.of("UTC","Asia/Riyadh","America/New_York")){sql(c,"SET TIME ZONE '"+zone+"'");for(int n=0;n<6;n++)try(var s=c.prepareStatement("SELECT created_at FROM sales_order WHERE id=?")){s.setObject(1,sqlId(tag+"order",n));try(var rs=s.executeQuery()){assertTrue(rs.next());assertEquals(at.get(n),rs.getObject(1,OffsetDateTime.class).toInstant());}}}
        }
        Set<UUID> selected=Set.of(sqlId(tag+"order",1),sqlId(tag+"order",2),sqlId(tag+"order",3));
        var orderRows=reports.orderRegister(period,null,sqlId("user",223),null);assertEquals(selected,new HashSet<>(orderRows.rows().stream().map(ReportQueryRepository.OrderRow::id).toList()));assertEquals(new BigDecimal("3.00"),orderRows.totals().gross());
        var issue=periods.resolve(ReportType.PRODUCTS_AND_SERVICES,ReportPeriodResolver.DateBasis.ISSUE,day,day);assertEquals(new BigDecimal("3.00"),reports.products(issue,null,null,sqlId("user",223),"PAID").totals().gross());
        var dates=new LinkedHashMap<String,Object>();for(var basis:List.of(ReportPeriodResolver.DateBasis.CREATION,ReportPeriodResolver.DateBasis.TASK_START,ReportPeriodResolver.DateBasis.TASK_END)){var p=periods.resolve(ReportType.TASK_OVERVIEW,basis,day,day);var tasks=reports.taskOverview(p,null,sqlId("user",223),null,null);assertEquals(3,tasks.distinctTaskCount());dates.put(basis.name(),tasks.rows().stream().map(t->t.id().toString()).toList());}
        var activity=finances.period(start,end);Set<UUID> controlOrders=new HashSet<>();for(int n=0;n<6;n++){controlOrders.add(sqlId(tag+"order",n));controlOrders.add(sqlId(tag+"rorder",n));}
        var payments=activity.events().stream().filter(e->selected.contains(e.orderId())&&e.type()==FinancialEventQuery.EventType.PAYMENT).toList();assertEquals(3,payments.size());
        var refunds=activity.events().stream().filter(e->controlOrders.contains(e.orderId())&&e.type()==FinancialEventQuery.EventType.REFUND).toList();assertEquals(3,refunds.size());
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(new SessionActor(sqlId("user",201),0),null,List.of()));
        try{
            var page=complaints.list(0,100,new ComplaintService.Filters(null,null,"Boundary "+tag,null,text,text));assertEquals(3,page.totalElements());
            var orderScreen=screen("order-register",text,"creation",Map.of("creatorId",sqlId("user",223).toString()));
            assertEquals(3,orderScreen.totalElements());assertEquals("3.00",orderScreen.totals().get("gross"));
            assertEquals(selected,new HashSet<>(orderScreen.rows().stream().map(row->UUID.fromString((String)row.get("id"))).toList()));
            var productScreen=screen("products-services",text,"issue",Map.of("creatorId",sqlId("user",223).toString(),"status","PAID"));assertEquals("3.00",productScreen.totals().get("gross"));
            for(String basis:List.of("creation","start","finish")){var taskScreen=screen("task-overview",text,basis,Map.of("creatorId",sqlId("user",223).toString()));assertEquals(3,taskScreen.totalElements());assertEquals(3,((Number)taskScreen.totals().get("distinctTaskCount")).intValue());}
            for(int n=0;n<6;n++){var events=screen("payment-refund-activity",text,"event",Map.of("orderId",sqlId(tag+"rorder",n).toString()));assertEquals(n>=1&&n<=3?1L:0L,events.rows().stream().filter(row->"REFUND".equals(row.get("eventType"))).count());}
        }finally{org.springframework.security.core.context.SecurityContextHolder.clearContext();}
        save("boundaries-"+text,facts("day",text,"startInclusive",start.toString(),"endExclusive",end.toString(),"instants",at.stream().map(Instant::toString).toList(),"selectedOrderIds",selected,"expectedIncludedPositions",List.of(1,2,3),"sessionZones",List.of("UTC","Asia/Riyadh","America/New_York"),"taskBases",dates,"controlPaymentEvents",payments.size(),"controlRefundEvents",refunds.size(),"complaintCount",3,"authorizedControllerReads",11,"controllerInvocation","server method with database-resolved protected manager; HTTP transport not exercised"));
    }
    private ReportResult screen(String type,String day,String basis,Map<String,String> filters)throws Exception {
        var values=new org.springframework.util.LinkedMultiValueMap<String,String>();values.add("dateBasis",basis);values.add("from",day);values.add("to",day);values.add("size","100");filters.forEach(values::add);
        var response=reportController.get(type,values);assertEquals(200,response.getStatusCode().value());assertNotNull(response.getBody());return response.getBody();
    }
    @Autowired ComplaintService complaints;

    @Test @Order(3) void decimalPrecisionAndJsonInputContractsRemainExactAtScale()throws Exception {
        assertTrue(ready);assertEquals("\"0.10\"",json.writeValueAsString(MoneyAmount.fromJson("0.10")));assertEquals(new BigDecimal("0.30"),MoneyAmount.fromJson("0.10").value().add(MoneyAmount.fromJson("0.20").value()));
        var rejected=new ArrayList<String>();for(String value:List.of("\"1.005\"","\"1e2\"","\"01.00\"","\"-0.01\"","0.1","1")){assertThrows(RuntimeException.class,()->json.readValue(value,MoneyAmount.class));rejected.add(value);}
        for(String value:List.of("\"1.0001\"","\"0.000\"","\"100000.001\"","1.001"))assertThrows(RuntimeException.class,()->json.readValue(value,QuantityAmount.class));
        assertEquals("0.30",jdbc.queryForObject("SELECT (0.1::numeric(16,2)+0.2::numeric(16,2))::text",String.class));assertEquals("1.01",jdbc.queryForObject("SELECT 1.005::numeric(16,2)::text",String.class));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM sales_order WHERE gross_total<>net_amount+vat_amount",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM order_line WHERE gross_after_discount<>net_amount+vat_amount OR quantity<>round(quantity,3)",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM (SELECT o.id FROM sales_order o JOIN order_line l ON l.order_id=o.id GROUP BY o.id HAVING o.net_amount<>sum(l.net_amount) OR o.vat_amount<>sum(l.vat_amount) OR o.gross_total<>sum(l.gross_after_discount)) invalid",Integer.class));
        var columns=jdbc.queryForList("SELECT table_name,column_name,numeric_precision,numeric_scale FROM information_schema.columns WHERE table_schema='public' AND data_type='numeric' ORDER BY table_name,ordinal_position");
        assertTrue(columns.stream().anyMatch(c->c.get("table_name").equals("order_line")&&c.get("column_name").equals("quantity")&&((Number)c.get("numeric_scale")).intValue()==3));
        save("decimal",Map.of("columns",columns,"strictMoneyJsonDenials",rejected,"moneyAddition","0.30","databaseTypmodRounding","1.005 -> 1.01 (API rejects extra precision)","allLineAndOrderTotalsExact",true));
    }

    @Test @Order(4) void everyForeignKeyIsValidatedAndHasNoOrphanIncludingCompositeLinks()throws Exception {
        assertTrue(ready);var facts=new ArrayList<Map<String,Object>>();
        String query="SELECT jsonb_agg(jsonb_build_object('name',c.conname,'child',c.conrelid::regclass::text,'parent',c.confrelid::regclass::text,'validated',c.convalidated,'childColumns',(SELECT array_agg(a.attname ORDER BY k.ord) FROM unnest(c.conkey) WITH ORDINALITY k(num,ord) JOIN pg_attribute a ON a.attrelid=c.conrelid AND a.attnum=k.num),'parentColumns',(SELECT array_agg(a.attname ORDER BY k.ord) FROM unnest(c.confkey) WITH ORDINALITY k(num,ord) JOIN pg_attribute a ON a.attrelid=c.confrelid AND a.attnum=k.num)) ORDER BY c.conname)::text FROM pg_constraint c WHERE c.contype='f' AND c.connamespace='public'::regnamespace";
        var keys=(List<Map<String,Object>>)json.readValue(jdbc.queryForObject(query,String.class),List.class);
        for(var key:keys){assertEquals(true,key.get("validated"));var child=(List<String>)key.get("childColumns");var parent=(List<String>)key.get("parentColumns");var nonnull=new ArrayList<String>();var equal=new ArrayList<String>();
            for(int i=0;i<child.size();i++){nonnull.add("c.\""+child.get(i)+"\" IS NOT NULL");equal.add("p.\""+parent.get(i)+"\"=c.\""+child.get(i)+"\"");}
            String anti="SELECT count(*) FROM "+key.get("child")+" c WHERE "+String.join(" AND ",nonnull)+" AND NOT EXISTS(SELECT 1 FROM "+key.get("parent")+" p WHERE "+String.join(" AND ",equal)+")";long orphan=jdbc.queryForObject(anti,Long.class);assertEquals(0,orphan,key.get("name").toString());var f=new LinkedHashMap<String,Object>(key);f.put("orphans",orphan);f.put("antiJoin",anti);facts.add(f);
        }
        save("foreign-keys",Map.of("keys",facts,"checked",facts.size(),"allOrphansZero",true));
    }

    @Test @Order(5) void deletionAndForeignKeyDenialsRetainProtectedHistory()throws Exception {
        assertTrue(ready);var denials=new ArrayList<Map<String,Object>>();Map<String,Object> before=counts();
        try(var c=db("rowad_runtime")){
            c.setAutoCommit(false);
            for(int n:List.of(1,2,3,16))reject(c,"DELETE FROM sales_order WHERE id='"+sqlId("order",n)+"'","23514",denials);
            reject(c,"DELETE FROM sales_order WHERE id='"+sqlId("order",20)+"'","23503",denials);
            for(int n:List.of(2,5,6))reject(c,"DELETE FROM production_task WHERE id='"+sqlId("task",n)+"'","23514",denials);
            for(String table:List.of("invoice","receipt","order_payment","order_refund","order_review_event","task_order_line_claim"))reject(c,"DELETE FROM "+table+" WHERE false","42501",denials);
            reject(c,"DELETE FROM catalog_item WHERE id='"+sqlId("item",1)+"'","23503",denials);
            reject(c,"DELETE FROM catalog_category WHERE id='00000000-0000-4000-8000-000000000001'","23503",denials);
            reject(c,"DELETE FROM file_object WHERE id='"+sqlId("file",2)+"'","23503",denials);
            reject(c,"INSERT INTO complaint(id,submitted_by,anonymous,type_code,title,body) VALUES('"+UUID.randomUUID()+"','"+UUID.randomUUID()+"',false,'OTHER','Invalid FK','Invalid FK fixture')","23503",denials);
            reject(c,"UPDATE complaint SET status='ACCEPTED',decision_reply='Valid reply',decided_by='"+UUID.randomUUID()+"',decided_at=clock_timestamp() WHERE id='"+sqlId("complaint",11)+"'","23503",denials);
            try(var s=c.createStatement()){assertEquals(1,s.executeUpdate("DELETE FROM sales_order WHERE id='"+sqlId("order",4)+"'"));}c.rollback();
            try(var s=c.createStatement()){assertEquals(1,s.executeUpdate("DELETE FROM production_task WHERE id='"+sqlId("task",1)+"'"));}assertEquals("1",scalar(c,"SELECT count(*) FROM task_order_line_claim WHERE order_line_id='"+sqlId("line-a",1)+"'"));c.rollback();
        }
        assertEquals(before,counts());save("deletion",Map.of("denials",denials,"rollbackCountsUnchanged",true,"eligibleDraftDeletionAllowed",true,"unstartedTaskDeletionAllowed",true,"permanentClaimRetained",true));
    }
    private void reject(Connection c,String statement,String state,List<Map<String,Object>> evidence)throws Exception {var point=c.setSavepoint();var failure=assertThrows(SQLException.class,()->sql(c,statement));assertEquals(state,failure.getSQLState(),statement);c.rollback(point);evidence.add(Map.of("sql",statement,"sqlState",state,"runtimeUser","rowad_runtime"));}

    private class MeasuredJdbc extends NamedParameterJdbcTemplate {
        private final NamedParameterJdbcTemplate plain;String label;
        MeasuredJdbc(DataSource data){super(data);plain=new NamedParameterJdbcTemplate(data);}
        @Override public <T> List<T> query(String statement,SqlParameterSource parameters,RowMapper<T> mapper){
            var rows=super.query(statement,parameters,mapper);measure(statement,parameters,rows.size(),label.startsWith("screen-orders-")?label+"-rows":label);return rows;
        }
        @Override public <T> T queryForObject(String statement,SqlParameterSource parameters,RowMapper<T> mapper){
            T result=super.queryForObject(statement,parameters,mapper);measure(statement,parameters,1,label+"-totals");return result;
        }
        private void measure(String statement,SqlParameterSource parameters,int returnedRows,String key){
            var plans=new ArrayList<Object>();for(int i=0;i<7;i++)plans.add(json.readValue(plain.queryForObject("EXPLAIN (ANALYZE,BUFFERS,FORMAT JSON) "+statement,parameters,String.class),List.class));
            var values=new LinkedHashMap<String,Object>();for(String name:parameters.getParameterNames()){Object v=parameters.getValue(name);values.put(name,Map.of("type",v.getClass().getSimpleName(),"value",v instanceof Timestamp t?t.toInstant().toString():v.toString()));}
            try{Files.writeString(root.resolve("database-evidence/production-scale-integrity/plan-"+key+".json"),json.writeValueAsString(Map.of("label",key,"sql",statement,"parameters",values,"plans",plans,"returnedRows",returnedRows,"samples",7,"sourceQueryExecuted",true,"runtimeUser","rowad_runtime")));}catch(Exception e){throw new RuntimeException(e);}
        }
    }
    @Test @Order(6) void measureActualSourceQueryPlansAndValidateIndexesAtScale()throws Exception {
        assertTrue(ready);try(var c=db("rowad_migrator")){sql(c,"ANALYZE");}
        var measured=new MeasuredJdbc(jdbc.getDataSource());var query=new ReportQueryRepository(measured);LocalDate day=LocalDate.of(2026,9,30);int measurements=0;
        for(String shape:List.of("day","month","year","creator-item")){var p=periods.resolve(ReportType.ORDER_REGISTER,ReportPeriodResolver.DateBasis.CREATION,shape.equals("year")?LocalDate.of(2025,10,5):shape.equals("month")?day.withDayOfMonth(1):day,day);measured.label="orders-"+shape;query.orders(p,shape.equals("creator-item")?sqlId("item",1):null,shape.equals("creator-item")?sqlId("user",1):null,null);measurements++;}
        for(var basis:List.of(ReportPeriodResolver.DateBasis.CREATION,ReportPeriodResolver.DateBasis.ISSUE)){measured.label="products-"+basis;query.products(periods.resolve(ReportType.PRODUCTS_AND_SERVICES,basis,day,day),null,null,null,null);measurements++;}
        for(var basis:List.of(ReportPeriodResolver.DateBasis.CREATION,ReportPeriodResolver.DateBasis.TASK_START,ReportPeriodResolver.DateBasis.TASK_END)){measured.label="tasks-"+basis;query.tasks(periods.resolve(ReportType.TASK_OVERVIEW,basis,day,day),null,null,null,null);measurements++;}
        measured.label="tasks-technician";query.tasks(periods.resolve(ReportType.TASK_OVERVIEW,ReportPeriodResolver.DateBasis.TASK_START,day,day),null,null,sqlId("user",204),null);measurements++;
        var registry=new ReportRegistry();var screenOrders=new OrderRegisterQuery(measured,jdbc);var screenTasks=new TaskReportSource(measured);
        for(String shape:List.of("day","month","year","creator-item")){
            LocalDate from=shape.equals("year")?LocalDate.of(2025,10,5):shape.equals("month")?day.withDayOfMonth(1):day;
            Map<String,String> values=shape.equals("creator-item")?Map.of("creatorId",sqlId("user",1).toString(),"itemId",sqlId("item",1).toString()):Map.of();
            var filter=new ReportFilter("creation",from,day,values,0,25);var definition=registry.require("order-register");measured.label="screen-orders-"+shape;screenOrders.read(definition,filter,periods.resolve(definition,filter));measurements+=2;
        }
        for(String basis:List.of("creation","start","finish","technician")){
            var filter=new ReportFilter(basis.equals("technician")?"start":basis,day,day,basis.equals("technician")?Map.of("technicianId",sqlId("user",204).toString()):Map.of(),0,25);
            var definition=registry.require("task-overview");measured.label="screen-tasks-"+basis;screenTasks.load(periods.resolve(definition,filter),filter,true);measurements++;
        }
        var indexes=jdbc.queryForList("SELECT c.relname name,t.relname table_name,pg_get_indexdef(i.indexrelid) definition,i.indisvalid valid,i.indisready ready,i.indislive live,pg_relation_size(i.indexrelid) bytes FROM pg_index i JOIN pg_class c ON c.oid=i.indexrelid JOIN pg_class t ON t.oid=i.indrelid WHERE c.relnamespace='public'::regnamespace ORDER BY c.relname");
        assertTrue(indexes.stream().allMatch(i->i.get("valid").equals(true)&&i.get("ready").equals(true)&&i.get("live").equals(true)));
        var sizes=jdbc.queryForList("SELECT relname,pg_total_relation_size(oid) bytes FROM pg_class WHERE relnamespace='public'::regnamespace AND relkind='r' ORDER BY relname");
        save("indexes",Map.of("indexInventory",indexes,"relationSizes",sizes,"actualSourceQueries",measurements,"explainSamplesPerQuery",7,"datasetCounts",counts(),"liveIndexesEdited",false,"newMigrationAdded",false,"performanceBudgetApproved",false));
    }
}

package com.rowad.reporting;

import com.rowad.identity.SessionActor;
import com.rowad.shared.validation.ApiInputException;
import com.rowad.testing.DisposableDatabaseGuard;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.LinkedMultiValueMap;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Finite registry-contract matrix; expected money/counts come from declared fixture plans. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named="ROWAD_DB_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ReportJoinFilterTests {
    private static final UUID PRINTING=UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String SCHEMA="rowad_report_join_"+UUID.randomUUID().toString().replace("-","");
    private static final String DAY="2026-10-10";
    private static final ZoneId RIYADH=ZoneId.of("Asia/Riyadh");
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry registry)throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        try(Connection c=connection();Statement s=c.createStatement()) {
            s.execute("CREATE SCHEMA "+SCHEMA);s.execute("GRANT USAGE ON SCHEMA "+SCHEMA+" TO rowad_runtime");
        }
        String url=System.getenv("ROWAD_DB_URL")+"?currentSchema="+SCHEMA;
        registry.add("spring.datasource.url",()->url);registry.add("spring.flyway.url",()->url);
        registry.add("spring.flyway.schemas",()->SCHEMA);registry.add("spring.flyway.default-schema",()->SCHEMA);
    }
    static Connection connection()throws Exception{return DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),System.getenv("ROWAD_DB_MIGRATION_USER"),System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));}
    @AfterAll void close()throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        try(Connection c=connection();Statement s=c.createStatement()){s.execute("DROP SCHEMA "+SCHEMA+" CASCADE");}
        String dir=System.getenv("ROWAD_TEST_EVIDENCE_DIR");if(dir!=null){Files.createDirectories(Path.of(dir));Files.writeString(Path.of(dir,"report-join-filter-coverage.json"),json.writeValueAsString(coverage));}
    }
    @AfterEach void clear(){SecurityContextHolder.clearContext();}
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired ReportController controller;
    @Autowired ReportRegistry registry;
    @Autowired ReportExportService exports;
    @Autowired ObjectMapper json;
    UUID creator,otherCreator,cashier,manager,technician,otherTech,itemA,itemB,paid;
    final List<O> orders=new ArrayList<>();final List<E> events=new ArrayList<>();final List<T> tasks=new ArrayList<>();
    final Map<String,Object> coverage=new LinkedHashMap<>();
    record O(UUID id,UUID creator,List<UUID> items,String status,long paid,boolean issued,String created,String issue,String number){long gross(){return 11500L*items.size();}}
    record E(UUID id,UUID order,UUID actor,String kind,long gross,String at){}
    record T(UUID id,UUID creator,UUID tech,String status,List<String> options,String created,String start,String end){}
    @BeforeAll void seed(){
        creator=user("EMPLOYEE","موظف ألف");otherCreator=user("EMPLOYEE","موظف باء");cashier=user("CASHIER","أمين اصطناعي");
        manager=user("SYSTEM_MANAGER","مدير اصطناعي");technician=user("TECHNICIAN","فني ألف");otherTech=user("TECHNICIAN","فني باء");
        itemA=item("صنف ألف","قطعة");itemB=item("صنف باء","متر");
        paid=planned(creator,List.of(itemA,itemB),"PAID",true,new long[]{2300,9200,11500});
        planned(creator,List.of(itemA,itemA,itemB),"PARTIALLY_PAID",false,new long[]{2300,9200});
        planned(otherCreator,List.of(itemB),"PAID",false,new long[]{11500});
        planned(creator,List.of(itemA),"PENDING_PAYMENT",false,new long[]{});
        planned(creator,List.of(itemA,itemB),"REFUNDED",true,new long[]{2300,20700});
        planned(otherCreator,List.of(itemB),"PENDING_PAYMENT",true,new long[]{});
        assertEquals(6,orders.size());assertEquals(8,events.stream().filter(e->e.kind.equals("PAYMENT")).count());
        coverage.put("productionTouched",false);coverage.put("fixtureOrders",6);coverage.put("payments",8);
        coverage.put("fullReleaseGate","NOT RUN");coverage.put("openPendingFinding","C98-D01");
    }
    UUID planned(UUID who,List<UUID> items,String status,boolean issued,long[] installments){
        UUID id=order(who,DAY+"T09:00:00Z",0,items.toArray(UUID[]::new));if(issued)issue(id,DAY+"T09:01:00Z");
        long received=0;UUID first=null;for(int n=0;n<installments.length;n++){
            long cents=installments[n];received+=cents;UUID p=payment(id,DAY+"T10:0"+n+":00Z",cents,received==11500L*items.size());if(first==null)first=p;
        }
        if(status.equals("REFUNDED")){
            UUID linked=first;transactions.executeWithoutResult(tx->{jdbc.update("INSERT INTO order_refund(id,order_id,payment_id,confirmed_by,refunded_at,net_amount,vat_amount,gross_amount) "
                    +"SELECT ?,id,?,?,'2026-10-10T11:00:00Z'::timestamptz,net_amount,vat_amount,gross_total FROM sales_order WHERE id=?",UUID.randomUUID(),linked,manager,id);
                jdbc.update("UPDATE sales_order SET status='REFUNDED',version=version+1 WHERE id=?",id);});
            events.add(new E(UUID.randomUUID(),id,manager,"REFUND",11500L*items.size(),DAY+"T11:00:00Z"));
        }
        orders.add(new O(id,who,items,status,received,issued,DAY+"T09:00:00Z",issued?DAY+"T09:01:00Z":null,
                String.format(Locale.ROOT,"%08d",jdbc.queryForObject("SELECT number_value FROM sales_order WHERE id=?",Long.class,id))));return id;
    }
    UUID payment(UUID id,String at,long cents,boolean complete){
        UUID p=UUID.randomUUID();BigDecimal gross=BigDecimal.valueOf(cents,2),net=gross.divide(new BigDecimal("1.15"),2,java.math.RoundingMode.HALF_UP),vat=gross.subtract(net);
        transactions.executeWithoutResult(tx->{jdbc.update("INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,net_amount,vat_amount,gross_amount) VALUES (?,?,?,?::timestamptz,?,?,?)",p,id,cashier,at,net,vat,gross);
            jdbc.update("INSERT INTO receipt(id,payment_id,order_id,invoice_id,number_value,issued_by,issued_at,snapshot_json,snapshot_html,template_version) "
                    +"SELECT ?,?,id,invoice_id,nextval('receipt_number_seq'),?,?::timestamptz,'{}'::jsonb,'إيصال اختبار','test-v1' FROM sales_order WHERE id=?",UUID.randomUUID(),p,cashier,at,id);
            jdbc.update("UPDATE sales_order SET status=?,version=version+1 WHERE id=?",complete?"PAID":"PARTIALLY_PAID",id);
        });events.add(new E(p,id,cashier,"PAYMENT",cents,at));return p;
    }
    @Test @Order(1) void multiplePaymentsLinksAttachmentsAndOptionsDoNotMultiplyFinancialValues(){
        Map<String,Map<String,Object>> before=new HashMap<>();for(var d:registry.all())if(!d.key().contains("task")&&!d.key().equals("technician-activity"))before.put(d.key(),read(d.key(),base(d)).totals());
        List<UUID> lines=jdbc.queryForList("SELECT id FROM order_line WHERE order_id=? ORDER BY position",UUID.class,paid);
        task(creator,null,"CREATED",List.of("CLEAR_ACRYLIC","METAL_BOARD"),lines.get(0),3);
        task(creator,technician,"COMPLETED",List.of("CLEAR_ACRYLIC","METAL_BOARD"),lines.get(1),3);
        task(otherCreator,technician,"IN_PROGRESS",List.of("CLEAR_ACRYLIC"),null,1);
        task(creator,otherTech,"FAILED",List.of("METAL_BOARD"),null,1);
        coverage.put("taskLinks",2);coverage.put("taskAttachments",8);coverage.put("taskOptionMemberships",6);
        for(var d:registry.all()){ReportResult r=read(d.key(),base(d));oracle(d.key(),base(d),r);if(before.containsKey(d.key()))assertEquals(before.get(d.key()),r.totals());}
        assertEquals("1150.00",read("order-register",Map.of()).totals().get("gross"));
        assertEquals("690.00",read("payment-refund-activity",Map.of()).totals().get("grossCollections"));
        assertEquals("230.00",read("payment-refund-activity",Map.of()).totals().get("refundOutflow"));
    }
    @Test @Order(2) void everyRegisteredFilterPresenceAndEnumCombinationUsesGoldenPredicates(){
        List<String> failures=new ArrayList<>();Map<String,Integer> count=new LinkedHashMap<>();for(var d:registry.all()){
            int n=0;for(var q:combinations(d)){q.put("size","1");ReportResult r=read(d.key(),q);collect(d.key(),q,r,failures);assertTrue(r.rows().size()<=1);n++;}count.put(d.key(),n);
        }coverage.put("filterCombinationsByFamily",count);coverage.put("filterCombinations",count.values().stream().mapToInt(Integer::intValue).sum());
        coverage.put("matrixMismatches",failures);assertTrue(failures.isEmpty(),"C100-R01: complete matrix has "+failures.size()+" golden mismatches; see coverage evidence");
    }
    @Test @Order(3) void grandTotalsFullFilteredResultSurviveEveryPageAndLargeLongOffset(){
        int n=0;for(var d:registry.all())for(String basis:d.dateBases().keySet()){
            var q=new LinkedHashMap<>(Map.of("dateBasis",basis,"size","100","from",DAY,"to",DAY));ReportResult full=read(d.key(),q);oracle(d.key(),q,full);
            List<Map<String,Object>> pages=new ArrayList<>();for(int page=0;page<=full.totalElements();page++){
                q.put("page",String.valueOf(page));q.put("size","1");ReportResult r=read(d.key(),q);oracle(d.key(),q,r);assertEquals(full.totals(),r.totals());pages.addAll(r.rows());n++;
            }assertEquals(full.rows(),pages,"Fixed server ordering and stable tie breakers "+d.key());
            q.put("page","999999999");q.put("size","100");ReportResult far=read(d.key(),q);assertTrue(far.rows().isEmpty());assertEquals(full.totalElements(),far.totalElements());assertEquals(full.totals(),far.totals());n++;
        }coverage.put("paginationChecks",n);coverage.put("largestOffset",99999999900L);
    }
    @Test @Order(4) void rejectsUnregisteredSortingSqlFieldsMalformedIdentifiersAndDuplicateInputs(){
        int n=0;for(var d:registry.all()){
            for(String field:List.of("sort","orderBy","direction","sortBy","gross desc; DROP TABLE sales_order--")){
                var q=base(d);q.put(field,"createdAt:desc");invalid(d.key(),q,"UNKNOWN_REPORT_FILTER");n++;
            }
            for(String field:d.filters().keySet()){
                if(field.endsWith("Id"))for(String value:List.of("1-1-1-1-1","not-a-uuid","00000000-0000-0000-0000-00000000000g","' OR 1=1--")){
                    var q=base(d);q.put(field,value);invalid(d.key(),q,"MALFORMED_UUID");n++;
                }
                var q=base(d);q.put(field," ");invalid(d.key(),q,"INVALID_REPORT_FILTER");n++;
                q=base(d);q.put(field,"x".repeat(201));invalid(d.key(),q,"INVALID_REPORT_FILTER");n++;
                q=base(d);q.put(field,"abc"+Character.toString(0)+"def");invalid(d.key(),q,"INVALID_REPORT_FILTER");n++;
                if(List.of("status","issueState","eventType","outcome","option").contains(field)){
                    q=base(d);q.put(field,"UNKNOWN");var rejected=q;assertThrows(ApiInputException.class,()->read(d.key(),rejected));n++;
                }
                if(field.endsWith("Id")){q=base(d);q.put(field,choices(d.key(),field).getFirst().toUpperCase(Locale.ROOT));var parsed=ReportFilter.parse(d,q);assertEquals(choices(d.key(),field).getFirst(),parsed.values().get(field));n++;}
            }
            for(var bad:List.of(Map.of("page","-1"),Map.of("page","1000000000"),Map.of("page","1;SELECT 1"),Map.of("size","0"),Map.of("size","101"),Map.of("from","2026-02-30"),Map.of("to","2026-1-1"),Map.of("from","2026-10-11","to","2026-10-10"),Map.of("dateBasis","o.created_at;--"))){
                var q=base(d);q.putAll(bad);assertThrows(ApiInputException.class,()->read(d.key(),q));n++;
            }
            actor(manager);var raw=new LinkedMultiValueMap<String,String>();base(d).forEach(raw::add);raw.add("size","1");raw.add("size","2");assertEquals("DUPLICATE_REPORT_FILTER",assertThrows(ApiInputException.class,()->controller.get(d.key(),raw)).code());n++;
        }
        for(String literal:List.of("' OR 1=1--","%","_","!","' UNION SELECT password_hash FROM app_user--")){
            var q=Map.of("customer",literal);ReportResult r=read("order-register",q);long expected=literal.equals("%")||literal.equals("_")||literal.equals("!")?6:0;assertEquals(expected,r.totalElements());n++;
        }
        for(var d:registry.all())for(String field:d.filters().keySet())if(field.endsWith("Id")){
            var q=base(d);q.put(field,"00000000-0000-0000-0000-000000000000");oracle(d.key(),q,read(d.key(),q));n++;
        }
        coverage.put("validationChecks",n);assertEquals(6,jdbc.queryForObject("SELECT count(*) FROM sales_order",Integer.class));
    }
    @Test @Order(5) void emptyIntervalsAndEveryDateBasisRespectInclusiveCalendarDays(){
        List<String> failures=new ArrayList<>();int n=0;for(var d:registry.all())for(String basis:d.dateBases().keySet()){
            for(var bounds:List.of(Map.<String,String>of(),Map.of("from",DAY),Map.of("to",DAY),Map.of("from",DAY,"to",DAY),Map.of("from","2026-10-11","to","2026-10-11"),Map.of("from","2026-10-09","to","2026-10-09"))){
                var q=new LinkedHashMap<>(bounds);q.put("dateBasis",basis);collect(d.key(),q,read(d.key(),q),failures);n++;
            }
        }
        ReportPeriodResolver p=new ReportPeriodResolver();for(var d:registry.all())for(String basis:d.dateBases().keySet()){
            var q=Map.of("dateBasis",basis,"from",DAY,"to",DAY);var resolved=p.resolve(d,ReportFilter.parse(d,q));
            assertEquals(Instant.parse("2026-10-09T21:00:00Z"),resolved.startInclusive());assertEquals(Instant.parse("2026-10-10T21:00:00Z"),resolved.endExclusive());n++;
        }
        for(String at:List.of("2026-10-09T20:59:59.999999Z","2026-10-09T21:00:00Z","2026-10-10T21:00:00Z")){
            UUID id=order(creator,at,0,itemA);issue(id,at);payment(id,at,11500,true);
            orders.add(new O(id,creator,List.of(itemA),"PAID",11500,true,at,at,
                    String.format(Locale.ROOT,"%08d",jdbc.queryForObject("SELECT number_value FROM sales_order WHERE id=?",Long.class,id))));
            taskAt(creator,technician,"COMPLETED",List.of("CLEAR_ACRYLIC"),null,1,at,at,at);
        }
        for(var d:registry.all())for(String basis:d.dateBases().keySet())for(String date:List.of("2026-10-09",DAY,"2026-10-11")){
            var q=Map.of("dateBasis",basis,"from",date,"to",date);collect(d.key(),q,read(d.key(),q),failures);n++;
        }
        coverage.put("dateBasisBoundaryChecks",n);coverage.put("exactBoundaryOrders",3);coverage.put("exactBoundaryTasks",3);coverage.put("dateMismatches",failures);
        assertTrue(failures.isEmpty(),"C100-R01: date matrix has "+failures.size()+" golden mismatches; see coverage evidence");
    }
    @Test @Order(6) void exportEachFamilyBasisIncludesFullFilteredSnapshotAndRejectsUnsafeRequestFields(){
        actor(manager);List<String> failures=new ArrayList<>();int matrix=0;
        for(var d:registry.all())for(var q:combinations(d)){
            ReportResult full=read(d.key(),q);collect(d.key(),q,full,failures);exportSnapshot(d.key(),q,full);matrix++;
        }
        coverage.put("exportFilterCombinations",matrix);coverage.put("exportGoldenMismatches",failures);
        int n=0;for(var d:registry.all())for(String basis:d.dateBases().keySet()){
            for(boolean empty:List.of(false,true)){
                var q=new LinkedHashMap<String,String>();q.put("dateBasis",basis);if(empty){q.put("from","2026-10-12");q.put("to","2026-10-12");}
                ReportResult full=read(d.key(),q);exportSnapshot(d.key(),q,full);n++;
            }
            for(var bad:List.<Map<String,?>>of(Map.of("page","0"),Map.of("size","25"),Map.of("sort","gross:desc"),Map.of("from",20261010),Map.of("creatorId","' OR 1=1--"))){
                var q=new LinkedHashMap<String,Object>();q.put("dateBasis",basis);q.putAll(bad);assertThrows(ApiInputException.class,()->exports.create(d.key(),q,UUID.randomUUID().toString()));n++;
            }
        }coverage.put("exportChecks",n);coverage.put("exportRowsLimit",ReportExportService.MAX_ROWS);coverage.put("exportDatasetBytesLimit",ReportExportService.MAX_DATASET_BYTES);coverage.put("activeJobsLimit",ReportExportService.MAX_ACTIVE_JOBS);
        assertTrue(failures.isEmpty(),"C100-R01: export matrix preserves "+failures.size()+" incorrect issue-cohort query results; see coverage evidence");
    }
    @Test @Order(7) void oneHundredOneOrdersCrossPageAndExportPartBoundaryWithoutLosingTotals(){
        for(int n=0;n<101;n++)order(creator,"2027-01-24T10:00:00Z",0,itemA);
        var q=Map.of("from","2027-01-24","to","2027-01-24");var first=new LinkedHashMap<>(q);first.put("size","100");ReportResult a=read("order-register",first);first.put("page","1");ReportResult b=read("order-register",first);
        assertEquals(100,a.rows().size());assertEquals(1,b.rows().size());assertEquals(101L,a.totalElements());assertEquals(a.totals(),b.totals());assertEquals("11615.00",a.totals().get("gross"));
        Set<Object> ids=new HashSet<>();a.rows().forEach(r->ids.add(r.get("id")));b.rows().forEach(r->ids.add(r.get("id")));assertEquals(101,ids.size());actor(manager);
        var made=exports.create("order-register",q,UUID.randomUUID().toString());assertEquals(101L,jdbc.queryForObject("SELECT row_count FROM report_job_dataset WHERE job_id=?",Long.class,made.resourceId()));assertEquals(2,jdbc.queryForObject("SELECT part_count FROM report_job_dataset WHERE job_id=?",Integer.class,made.resourceId()));assertEquals(101L,jdbc.queryForObject("SELECT sum(row_count) FROM report_job_dataset_part WHERE job_id=?",Long.class,made.resourceId()));coverage.put("crossPageRows",101);
    }
    @Test @Order(8) void thirtyTwoActiveJobsRejectAnotherExportBeforeAllocatingASnapshot(){
        actor(manager);String terminal="UPDATE report_job SET state='FAILED',next_attempt_at=NULL,claim_token=NULL,lease_expires_at=NULL,worker_id=NULL,completed_at=clock_timestamp(),result_storage_key=NULL,result_sha256=NULL,result_byte_size=NULL,result_part_count=NULL,result_media_type=NULL,expires_at=NULL,updated_at=clock_timestamp()";
        jdbc.update(terminal);
        transactions.executeWithoutResult(tx->{for(int n=0;n<32;n++){
            UUID id=UUID.randomUUID();jdbc.update("INSERT INTO report_job(id,requester_id,report_type,filters_json,as_of,state,attempts,next_attempt_at,claimed_at,claim_token,lease_expires_at,worker_id) VALUES (?,?,'ORDER_REGISTER','{}'::jsonb,CURRENT_TIMESTAMP,'RUNNING',1,NULL,CURRENT_TIMESTAMP,?,CURRENT_TIMESTAMP+INTERVAL '1 hour','fixture-quota-owner')",id,manager,UUID.randomUUID());
            jdbc.update("INSERT INTO report_job_dataset(job_id,manifest_json,row_count,byte_count,part_count,discard_after) VALUES (?,'{}'::jsonb,0,0,0,CURRENT_TIMESTAMP+INTERVAL '24 hours')",id);
        }});
        try{
            long before=jdbc.queryForObject("SELECT count(*) FROM report_job",Long.class);
            var failure=assertThrows(com.rowad.operations.BusinessRuleException.class,()->exports.create("order-register",Map.of(),UUID.randomUUID().toString()));
            assertEquals("REPORT_EXPORT_QUEUE_FULL",failure.code());assertEquals(before,jdbc.queryForObject("SELECT count(*) FROM report_job",Long.class));coverage.put("queueAdmissionAt32","PASS_NO_EXTRA_JOB");
        }finally{jdbc.update(terminal);}
    }
    Map<String,String> base(ReportRegistry.Definition d){return new LinkedHashMap<>(Map.of("dateBasis",new TreeSet<>(d.dateBases().keySet()).first()));}
    List<Map<String,String>> combinations(ReportRegistry.Definition d){
        List<Map<String,String>> all=new ArrayList<>();for(String basis:new TreeSet<>(d.dateBases().keySet())){
            List<Map<String,String>> cs=new ArrayList<>();cs.add(new LinkedHashMap<>(Map.of("dateBasis",basis)));
            for(String field:new TreeSet<>(d.filters().keySet())){List<Map<String,String>> next=new ArrayList<>();for(var c:cs){next.add(c);for(String v:choices(d.key(),field)){var q=new LinkedHashMap<>(c);q.put(field,v);next.add(q);}}cs=next;}all.addAll(cs);
        }return all;
    }
    void collect(String type,Map<String,String> q,ReportResult r,List<String> failures){
        try{oracle(type,q,r);}catch(AssertionError e){failures.add(type+" "+new TreeMap<>(q)+" "+e.getMessage());}
    }
    void exportSnapshot(String type,Map<String,String> q,ReportResult full){
        String key=UUID.randomUUID().toString();var made=exports.create(type,q,key);assertEquals(202,made.statusCode());assertEquals(made.resourceId(),exports.create(type,q,key).resourceId());
        Map<?,?> manifest=json.readValue(jdbc.queryForObject("SELECT manifest_json::text FROM report_job_dataset WHERE job_id=?",String.class,made.resourceId()),Map.class);
        assertEquals(full.totalElements(),((Number)manifest.get("totalElements")).longValue());assertEquals(json.readValue(json.writeValueAsString(full.totals()),Map.class),manifest.get("totals"));
        assertEquals(full.totalElements(),jdbc.queryForObject("SELECT coalesce(sum(row_count),0) FROM report_job_dataset_part WHERE job_id=?",Long.class,made.resourceId()));
        List<Object> saved=new ArrayList<>();for(String part:jdbc.queryForList("SELECT rows_json::text FROM report_job_dataset_part WHERE job_id=? ORDER BY part_number",String.class,made.resourceId()))saved.addAll(json.readValue(part,List.class));
        assertEquals(json.readValue(json.writeValueAsString(full.rows()),List.class),saved);
        // Fixture-only terminal transition releases admission slots; saved snapshots remain for validation.
        jdbc.update("UPDATE report_job SET state='FAILED',next_attempt_at=NULL,claim_token=NULL,lease_expires_at=NULL,worker_id=NULL,completed_at=clock_timestamp(),result_storage_key=NULL,result_sha256=NULL,result_byte_size=NULL,result_part_count=NULL,result_media_type=NULL,expires_at=NULL,updated_at=clock_timestamp() WHERE id=?",made.resourceId());
    }
    List<String> choices(String type,String field){return switch(field){
        case "status" -> type.equals("task-overview")?List.of("CREATED","IN_PROGRESS","COMPLETED","FAILED"):List.of("PENDING_PAYMENT","PARTIALLY_PAID","PAID","REFUNDED");
        case "issueState" -> List.of("ISSUED","UNISSUED");case "eventType" -> List.of("PAYMENT","REFUND");case "outcome" -> List.of("COMPLETED","FAILED");
        case "option" -> List.of("CLEAR_ACRYLIC","METAL_BOARD","CUSTOMER_WALL","VINYL_BOARD","FOREX","WHITE_ACRYLIC","BLACK_ACRYLIC");
        case "creatorId" -> List.of(creator.toString());case "itemId" -> List.of(itemA.toString());case "categoryId" -> List.of(PRINTING.toString());
        case "actorId" -> List.of(cashier.toString());case "orderId" -> List.of(paid.toString());case "technicianId" -> List.of(technician.toString());
        case "customer" -> List.of("%_!");case "customerPhone" -> List.of("0533333333");case "number" -> List.of(orders.stream().filter(o->o.id.equals(paid)).findFirst().orElseThrow().number);
        default -> throw new AssertionError("Uncovered registry filter "+field);
    };}
    void invalid(String type,Map<String,String> q,String code){assertEquals(code,assertThrows(ApiInputException.class,()->read(type,q)).code());}
    ReportResult read(String type,Map<String,String> filters){actor(manager);var raw=new LinkedMultiValueMap<String,String>();filters.forEach(raw::add);return controller.get(type,raw).getBody();}
    void actor(UUID id){SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(new SessionActor(id,0),null,List.of()));}
    boolean eq(Map<String,String> q,String key,Object actual){return !q.containsKey(key)||Objects.equals(q.get(key),String.valueOf(actual));}
    boolean date(Map<String,String> q,String at){if(at==null)return false;String day=Instant.parse(at).atZone(RIYADH).toLocalDate().toString();return (!q.containsKey("from")||day.compareTo(q.get("from"))>=0)&&(!q.containsKey("to")||day.compareTo(q.get("to"))<=0);}
    String money(long cents){return BigDecimal.valueOf(cents,2).toPlainString();}
    void value(ReportResult r,String key,long cents){assertEquals(money(cents),r.totals().get(key),r.type()+" "+key);}
    void count(ReportResult r,String key,long n){assertEquals(n,((Number)r.totals().get(key)).longValue(),r.type()+" "+key);}
    long current(O o){return o.status.equals("PAID")?o.gross():o.status.equals("PARTIALLY_PAID")?o.paid:0;}
    long pending(O o){return o.status.equals("PENDING_PAYMENT")?o.gross():o.status.equals("PARTIALLY_PAID")?o.gross()-o.paid:0;}
    void oracle(String type,Map<String,String> q,ReportResult r){
        String basis=q.getOrDefault("dateBasis",type.equals("payment-refund-activity")?"event":type.equals("technician-activity")?"start":"creation");
        List<O> os=orders.stream().filter(o->date(q,basis.equals("issue")?o.issue:o.created)&&eq(q,"creatorId",o.creator)&&eq(q,"status",o.status)&&(!q.containsKey("itemId")||o.items.stream().anyMatch(i->i.toString().equals(q.get("itemId"))))&&eq(q,"issueState",o.issued?"ISSUED":"UNISSUED")&&eq(q,"number",o.number)&&eq(q,"customerPhone","0533333333")&&(!q.containsKey("customer")||"fixture %_! customer".contains(q.get("customer").toLowerCase(Locale.ROOT)))).toList();
        switch(type){
            case "order-register" -> {assertEquals(os.size(),r.totalElements());count(r,"orderCount",os.size());value(r,"gross",os.stream().mapToLong(O::gross).sum());value(r,"net",os.stream().mapToLong(o->10000L*o.items.size()).sum());value(r,"vat",os.stream().mapToLong(o->1500L*o.items.size()).sum());value(r,"discount",0);value(r,"paidTotal",os.stream().mapToLong(O::paid).sum());value(r,"remainingBalance",os.stream().mapToLong(o->o.gross()-o.paid).sum());}
            case "current-financial-position" -> {assertEquals(4,r.totalElements());count(r,"orderCount",os.size());value(r,"currentlyPaid",os.stream().mapToLong(this::current).sum());value(r,"pendingBalance",os.stream().mapToLong(this::pending).sum());value(r,"recordedRefunds",os.stream().filter(o->o.status.equals("REFUNDED")).mapToLong(O::gross).sum());value(r,"nonRefundedOrderValue",os.stream().filter(o->!o.status.equals("REFUNDED")).mapToLong(O::gross).sum());}
            case "sales-by-employee" -> {assertEquals(os.stream().map(O::creator).distinct().count(),r.totalElements());count(r,"orderCount",os.size());value(r,"createdValue",os.stream().mapToLong(O::gross).sum());value(r,"issuedValue",os.stream().filter(O::issued).mapToLong(O::gross).sum());value(r,"paidValue",os.stream().mapToLong(this::current).sum());value(r,"pendingValue",os.stream().mapToLong(this::pending).sum());value(r,"refundedValue",os.stream().filter(o->o.status.equals("REFUNDED")).mapToLong(O::gross).sum());}
            case "products-services" -> {List<UUID> ls=os.stream().flatMap(o->o.items.stream()).filter(i->eq(q,"itemId",i)&&eq(q,"categoryId",PRINTING)).toList();assertEquals(ls.stream().distinct().count(),r.totalElements());value(r,"gross",11500L*ls.size());value(r,"net",10000L*ls.size());value(r,"vat",1500L*ls.size());value(r,"discount",0);}
            case "payment-refund-activity" -> {List<E> es=events.stream().filter(e->date(q,e.at)&&eq(q,"actorId",e.actor)&&eq(q,"orderId",e.order)&&eq(q,"eventType",e.kind)).toList();long pay=es.stream().filter(e->e.kind.equals("PAYMENT")).mapToLong(E::gross).sum(),ref=es.stream().filter(e->e.kind.equals("REFUND")).mapToLong(E::gross).sum();assertEquals(es.size(),r.totalElements());value(r,"grossCollections",pay);value(r,"refundOutflow",ref);value(r,"netCollections",pay-ref);}
            case "internal-vat" -> {List<O> cohort=orders.stream().filter(o->basis.equals("issue")?o.issued&&date(q,o.issue):events.stream().anyMatch(e->e.order.equals(o.id)&&date(q,e.at))).toList();long issued=cohort.stream().filter(O::issued).mapToLong(o->o.items.size()).sum(),cur=cohort.stream().filter(o->o.issued&&!o.status.equals("REFUNDED")).mapToLong(o->o.items.size()).sum();List<E> es=events.stream().filter(e->cohort.stream().anyMatch(o->o.id.equals(e.order))&&(basis.equals("issue")||date(q,e.at))).toList();long pay=es.stream().filter(e->e.kind.equals("PAYMENT")).mapToLong(E::gross).sum(),ref=es.stream().filter(e->e.kind.equals("REFUND")).mapToLong(E::gross).sum();assertEquals(4,r.totalElements());value(r,"issuedNet",issued*10000);value(r,"issuedVat",issued*1500);value(r,"currentIssuedNet",cur*10000);value(r,"currentIssuedVat",cur*1500);assertEquals(BigDecimal.valueOf(pay,2).divide(new BigDecimal("1.15"),2,java.math.RoundingMode.HALF_UP).toPlainString(),r.totals().get("paidNet"));value(r,"refundedGross",ref);}
            case "task-overview","technician-activity" -> {List<T> ts=tasks.stream().filter(t->date(q,basis.equals("start")?t.start:basis.equals("finish")?t.end:t.created)&&eq(q,"creatorId",t.creator)&&eq(q,"technicianId",t.tech)&&eq(q,"status",t.status)&&eq(q,"outcome",t.status)&&(!q.containsKey("option")||t.options.contains(q.get("option")))).toList();if(type.equals("task-overview")){assertEquals(ts.size(),r.totalElements());count(r,"distinctTaskCount",ts.size());count(r,"createdCount",ts.stream().filter(t->t.status.equals("CREATED")).count());count(r,"inProgressCount",ts.stream().filter(t->t.status.equals("IN_PROGRESS")).count());}else{assertEquals(ts.stream().filter(t->t.tech!=null&&t.start!=null).map(T::tech).distinct().count(),r.totalElements());count(r,"startedCount",ts.stream().filter(t->t.start!=null&&t.tech!=null).count());count(r,"activeCount",ts.stream().filter(t->t.status.equals("IN_PROGRESS")).count());}count(r,"completedCount",ts.stream().filter(t->t.status.equals("COMPLETED")).count());count(r,"failedCount",ts.stream().filter(t->t.status.equals("FAILED")).count());}
            default -> throw new AssertionError(type);
        }
    }
    void task(UUID who,UUID tech,String status,List<String> opts,UUID line,int files){
        taskAt(who,tech,status,opts,line,files,DAY+"T09:00:00Z",tech==null?null:DAY+"T10:00:00Z",List.of("COMPLETED","FAILED").contains(status)?DAY+"T11:00:00Z":null);
    }
    void taskAt(UUID who,UUID tech,String status,List<String> opts,UUID line,int files,String created,String start,String end){
        UUID id=UUID.randomUUID();
        transactions.executeWithoutResult(tx->{jdbc.update("INSERT INTO production_task(id,number_value,created_by,title,created_at,updated_at) VALUES (?,nextval('task_number_seq'),?,'مهمة وصلات',?::timestamptz,?::timestamptz)",id,who,created,created);
            if(line!=null)jdbc.update("INSERT INTO task_order_line(task_id,order_line_id,position) VALUES (?,?,1)",id,line);
            for(int n=1;n<=files;n++){UUID file=UUID.randomUUID();jdbc.update("INSERT INTO file_object(id,storage_key,original_name,byte_size,mime_classification,sha256,uploader_id,verified_at) VALUES (?,?,'fixture.pdf',100,'application/pdf',?,?,CURRENT_TIMESTAMP)",file,UUID.randomUUID(),"c".repeat(64),who);jdbc.update("INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position,order_line_id) VALUES (?,?,?,'DESIGN',?,?)",id,file,who,n,line);}
            for(String opt:opts)jdbc.update("INSERT INTO task_application_option(task_id,option_code,label_snapshot) SELECT ?,code,name_ar FROM application_option WHERE code=?",id,opt);
            if(tech!=null)jdbc.update("UPDATE production_task SET status='IN_PROGRESS',assigned_technician_id=?,started_at=?::timestamptz,updated_at=?::timestamptz WHERE id=?",tech,start,start,id);
            if(end!=null)jdbc.update("UPDATE production_task SET status=?,ended_at=?::timestamptz,updated_at=?::timestamptz,failure_reason=? WHERE id=?",status,end,end,status.equals("FAILED")?"تعذر التنفيذ":null,id);
        });tasks.add(new T(id,who,tech,status,opts,created,start,end));
    }
    private UUID user(String role, String name) {
        UUID id = UUID.randomUUID();
        String username = "matrix" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,?, 'test',false)",
                id, username, username, name);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code=?", UUID.randomUUID(), id, role);
        return id;
    }

    private UUID item(String name, String unit) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,?,?,'PRODUCT',?,115.00,true)", id, name, PRINTING, unit);
        return id;
    }

    private UUID order(UUID createdBy, String createdAt, int discountPct, UUID... items) {
        UUID id = UUID.randomUUID();
        int before = 115 * items.length;
        int discount = discountPct == 10 ? items.length * 11 : 0;
        transactions.executeWithoutResult(ignored -> {
            jdbc.update("INSERT INTO sales_order(id,number_value,created_by,pricing_mode,"
                    + "discount_pct,total_before_discount,discount_amount,net_amount,vat_amount,"
                    + "gross_total,created_at,updated_at) VALUES (?,nextval('order_number_seq'),?,"
                    + "'CATALOG',?,?,?,?,?, ?,CAST(? AS timestamptz),CAST(? AS timestamptz))",
                    id, createdBy, discountPct, before, discount,
                    discountPct == 10 ? 90 * items.length : 100 * items.length,
                    discountPct == 10 ? 13.5 * items.length : 15 * items.length,
                    discountPct == 10 ? 103.5 * items.length : before, createdAt, createdAt);
            for (int n = 0; n < items.length; n++) {
                String unit = items[n].equals(itemA) ? "قطعة" : "متر";
                jdbc.update("INSERT INTO order_line(id,order_id,position,catalog_item_id,"
                        + "category_id,category_code_snapshot,category_name_snapshot,kind_snapshot,"
                        + "name_snapshot,unit_snapshot,catalog_price_gross_snapshot,"
                        + "applied_unit_price_gross,quantity,vat_rate_pct,gross_before_discount,"
                        + "discount_amount,net_amount,vat_amount,gross_after_discount,"
                        + "catalog_version_snapshot) VALUES (?,?,?,?,?,'PRINTING','الطباعة',"
                        + "'PRODUCT',?,?,115.00,115.00,1.000,15,115.00,?,?,?,?,0)",
                        UUID.randomUUID(), id, n + 1, items[n], PRINTING,
                        items[n].equals(itemA) ? "صنف ألف" : "صنف باء", unit,
                        discountPct == 10 ? 11.50 : 0.00,
                        discountPct == 10 ? 90.00 : 100.00,
                        discountPct == 10 ? 13.50 : 15.00,
                        discountPct == 10 ? 103.50 : 115.00);
            }
        });
        jdbc.update("UPDATE sales_order SET customer_name='Fixture %_! customer',customer_phone='0533333333' WHERE id=?", id);
        return id;
    }

    private void issue(UUID order, String time) {
        transactions.executeWithoutResult(ignored -> {
            UUID invoice = UUID.randomUUID();
            jdbc.update("INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,"
                    + "snapshot_json,snapshot_html,template_version) VALUES (?,? ,"
                    + "nextval('invoice_number_seq'),?,CAST(? AS timestamptz),"
                    + "CAST('{}' AS jsonb),'لقطة فاتورة','test-v1')", invoice, order, cashier, time);
            jdbc.update("UPDATE sales_order SET invoice_id=?,version=version+1 WHERE id=?",
                    invoice, order);
        });
    }

}

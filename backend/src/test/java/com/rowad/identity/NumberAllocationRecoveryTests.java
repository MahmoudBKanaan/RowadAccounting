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

/** Actual four-namespace allocation, concurrent business writes and native recovery. */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.junit.jupiter.api.parallel.Execution(org.junit.jupiter.api.parallel.ExecutionMode.SAME_THREAD)
@EnabledIfEnvironmentVariable(named="ROWAD_NUMBER_ALLOCATION_RUN_ID",matches="[a-f0-9]{32}")
class NumberAllocationRecoveryTests {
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
    private final List<Map<String,Object>> requests=Collections.synchronizedList(new ArrayList<>());
    @DynamicPropertySource static void destination(DynamicPropertyRegistry properties)throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();root=Path.of(System.getenv("ROWAD_NUMBER_ALLOCATION_ROOT")).toRealPath();
        assertEquals(Path.of("C:/RowadBuildCache/disposable/number-allocation-recovery").toRealPath(),root.getParent());
        assertEquals(root.resolve("cluster"),Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath());
        assertEquals(System.getenv("ROWAD_NUMBER_ALLOCATION_RUN_ID"),Files.readString(root.resolve("ROWAD_FRESH_MIGRATION.marker")).trim());
        Files.createDirectories(root.resolve("database-evidence/number-allocation-recovery"));
        keyStore=root.resolve("loopback.p12").toRealPath();
        properties.add("server.ssl.enabled",()->true);properties.add("server.ssl.key-store",()->keyStore.toUri().toString());
        properties.add("server.ssl.key-store-type",()->"PKCS12");properties.add("server.ssl.key-store-password",()->TLS_PASSWORD);
        properties.add("spring.datasource.hikari.maximum-pool-size",()->8);
        properties.add("ROWAD_RENDERER_JAR",()->"");properties.add("rowad.backup.command-root",()->"");properties.add("rowad.backup.command-status-manifest",()->"");
    }
    @BeforeEach void prepare(){
        DisposableDatabaseGuard.verifyEnvironmentAndServer();prefix="numbers39_"+UUID.randomUUID().toString().replace("-","")+"_";password="Aa1!"+UUID.randomUUID();
        manager=user("manager","SYSTEM_MANAGER");secondManager=user("second","SYSTEM_MANAGER");creator=user("creator","EMPLOYEE");cashier=user("cashier","CASHIER");technician=user("technician","TECHNICIAN");
        item=UUID.randomUUID();jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES (?,'صنف مراجعة معزول',?,'PRODUCT','قطعة',115.00,true)",item,UUID.fromString("00000000-0000-4000-8000-000000000001"));
    }
    @AfterEach void retire(){SecurityContextHolder.clearContext();DisposableDatabaseGuard.verifyEnvironmentAndServer();for(UUID id:fixtureUsers)jdbc.update("UPDATE app_user SET active=false WHERE id=?",id);}



    private static final List<String> KINDS=List.of("order","invoice","receipt","task");
    private static String table(String kind){return switch(kind){case "order"->"sales_order";case "task"->"production_task";default->kind;};}
    private static long first(String kind){return kind.equals("order")?0:1;}
    private static String restored(){return "rowad_numbers_"+System.getenv("ROWAD_NUMBER_ALLOCATION_RUN_ID").substring(0,8)+"_restored";}
    private static String freshRestored(){return "rowad_numbers_"+System.getenv("ROWAD_NUMBER_ALLOCATION_RUN_ID").substring(0,8)+"_fresh";}
    private static String url(String database){return "jdbc:postgresql://127.0.0.1:55435/"+database;}
    private Connection db(String database,String user)throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        assertTrue(database.equals("rowad_test_0205")||database.equals(restored())||database.equals(freshRestored()));
        assertTrue(List.of("postgres","rowad_migrator","rowad_runtime","rowad_backup").contains(user));
        return DriverManager.getConnection(url(database),user,"disposable-trust-only");
    }
    private static void execute(Connection c,String sql)throws Exception {try(var s=c.createStatement()){s.execute(sql);}}
    private static String scalar(Connection c,String sql)throws Exception {try(var s=c.createStatement();var r=s.executeQuery(sql)){assertTrue(r.next());return r.getString(1);}}
    private void evidence(String name,Map<String,?> facts)throws Exception {
        var value=new LinkedHashMap<String,Object>(facts);value.put("instruction",39);value.put("state","PASS");value.put("runId",System.getenv("ROWAD_NUMBER_ALLOCATION_RUN_ID"));
        value.put("requests",new ArrayList<>(requests));value.put("productionTouched",false);
        Files.writeString(root.resolve("database-evidence/number-allocation-recovery/"+name+".json"),json.writeValueAsString(value));
    }
    private long allocate(Connection c,String kind){return new com.rowad.operations.BusinessNumberAllocator(new org.springframework.jdbc.core.JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(c,true))).allocate(com.rowad.operations.BusinessNumberAllocator.Kind.valueOf(kind.toUpperCase(Locale.ROOT)));}
    @FunctionalInterface interface Work {long run(int index)throws Exception;}
    private List<Long> concurrent(int count,Work work)throws Exception {
        var pool=Executors.newFixedThreadPool(8);var barrier=new CyclicBarrier(8);
        try {var jobs=new ArrayList<Callable<Long>>();for(int i=0;i<count;i++){int index=i;jobs.add(()->{barrier.await(30,TimeUnit.SECONDS);return work.run(index);});}
            var values=new ArrayList<Long>();for(var future:pool.invokeAll(jobs,90,TimeUnit.SECONDS)){assertFalse(future.isCancelled());values.add(future.get());}
            assertEquals(count,new HashSet<>(values).size());return values;
        } finally {pool.shutdownNow();assertTrue(pool.awaitTermination(30,TimeUnit.SECONDS));}
    }
    @Test @Order(1) void freshIndependentContractsAndInitialValues()throws Exception {
        var facts=new LinkedHashMap<String,Object>();
        try(var c=db("rowad_test_0205","rowad_migrator")){
            for(String kind:KINDS){String sequence=kind+"_number_seq";
                assertEquals("1",scalar(c,"SELECT count(*) FROM pg_sequences WHERE schemaname='public' AND sequencename='"+sequence+"' AND start_value="+first(kind)+" AND min_value="+first(kind)+" AND max_value=99999999 AND increment_by=1 AND NOT cycle AND cache_size=1 AND data_type='bigint'::regtype"));
                assertEquals(first(kind)+":false",scalar(c,"SELECT last_value::text||':'||is_called::text FROM "+sequence));
                assertEquals("0",scalar(c,"SELECT count(*) FROM "+table(kind)));facts.put(kind,Map.of("first",first(kind),"isCalled",false));
            }
        }
        String original=snapshot("rowad_test_0205");Files.writeString(root.resolve("source-before-unallocated-dump.json"),original);
        Path pg=root.resolve("tools/postgres/pgsql/bin").toRealPath(),dump=root.resolve("number-fresh-recovery.dump");String destination=freshRestored();
        nativeRun("numbers-empty-backup",pg.resolve("pg_dump.exe"),List.of("-h","127.0.0.1","-p","55435","-U","rowad_backup","-d","rowad_test_0205","--format=custom","--file",dump.toString()));
        try(var c=db("rowad_test_0205","postgres")){execute(c,"CREATE DATABASE "+destination+" OWNER rowad_migrator");execute(c,"REVOKE ALL ON DATABASE "+destination+" FROM PUBLIC");execute(c,"GRANT CONNECT ON DATABASE "+destination+" TO rowad_runtime,rowad_backup");}
        try(var c=db(destination,"rowad_migrator")){assertEquals("0",scalar(c,"SELECT count(*) FROM pg_class WHERE relnamespace='public'::regnamespace AND relkind IN('r','S')"));}
        nativeRun("numbers-empty-restore",pg.resolve("pg_restore.exe"),List.of("--exit-on-error","--no-owner","--role=rowad_migrator","-h","127.0.0.1","-p","55435","-U","rowad_migrator","-d",destination,dump.toString()));
        assertEquals(original,snapshot(destination));Files.writeString(root.resolve("fresh-restored-before-allocation.json"),snapshot(destination));
        var firstRecovered=new LinkedHashMap<String,Object>();for(String kind:KINDS)try(var c=db(destination,"rowad_runtime")){long value=allocate(c,kind);assertEquals(first(kind),value);firstRecovered.put(kind,value);assertEquals("0",scalar(c,"SELECT count(*) FROM "+table(kind)));}
        assertEquals(original,snapshot("rowad_test_0205"));
        facts.put("zeroBusinessDumpSha256",HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(dump))));facts.put("firstRecoveredValues",firstRecovered);facts.put("zeroBusinessRecordsRestored",true);facts.put("freshRestoredDatabase",destination);
        evidence("fresh-contracts",facts);
    }
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"order","invoice","receipt","task"}) @Order(2)
    void allNamespacesAreConcurrentRollbackSafeAndCannotWrap(String kind)throws Exception {
        long initial,rolledBack,next,maximum;
        try(var c=db("rowad_test_0205","rowad_runtime")) {
            execute(c,"CREATE TEMP SEQUENCE "+kind+"_number_seq AS bigint INCREMENT BY 1 MINVALUE "+first(kind)+" MAXVALUE 99999999 START WITH "+first(kind)+" NO CYCLE CACHE 1");
            initial=allocate(c,kind);assertEquals(first(kind),initial);c.setAutoCommit(false);rolledBack=allocate(c,kind);c.rollback();next=allocate(c,kind);assertEquals(rolledBack+1,next);c.rollback();
            execute(c,"SELECT setval('"+kind+"_number_seq',99999999,false)");maximum=allocate(c,kind);assertEquals(99999999,maximum);
            var error=assertThrows(com.rowad.operations.BusinessRuleException.class,()->allocate(c,kind));assertEquals(kind.toUpperCase(Locale.ROOT)+"_NUMBER_EXHAUSTED",error.code());assertEquals(org.springframework.http.HttpStatus.CONFLICT,error.status());c.rollback();
            assertEquals("1",scalar(c,"SELECT count(*) FROM "+kind+"_number_seq WHERE last_value=99999999 AND is_called"));
        }
        List<Long> values=concurrent(64,index->{try(var c=db("rowad_test_0205","rowad_runtime")){return allocate(c,kind);}});
        assertTrue(values.stream().allMatch(v->v>=first(kind)&&v<=99999999));
        evidence("allocation-"+kind,Map.of("kind",kind,"temporaryFirst",initial,"rolledBack",rolledBack,"afterRollback",next,"maximum",maximum,"exhaustionCode",kind.toUpperCase(Locale.ROOT)+"_NUMBER_EXHAUSTED","concurrentPublicValues",values,"workers",8));
    }
    @Test @Order(3) void concurrentAuthenticatedBusinessCreationUsesFourUniqueNamespaces()throws Exception {
        var rows=Collections.synchronizedList(new ArrayList<Map<String,Object>>());
        concurrent(8,index->{UUID order=create("CATALOG","115.00",0);var employee=login("creator");
            assertStatus(send(employee,"POST","/api/v1/orders/"+order+"/invoice",null,0L),201);
            assertStatus(send(login("cashier"),"POST","/api/v1/orders/"+order+"/payment",Map.of("amount","5.00"),null),200);
            UUID task=createTask(order);
            var row=new LinkedHashMap<String,Object>();row.put("orderId",order);row.put("taskId",task);
            for(String kind:KINDS){String where=kind.equals("task")?"id='"+task+"'":kind.equals("order")?"id='"+order+"'":"order_id='"+order+"'";
                row.put(kind,jdbc.queryForObject("SELECT number_value FROM "+table(kind)+" WHERE "+where,Long.class));
                if(!kind.equals("order")){String expected=(kind.equals("task")?"T":kind.equals("invoice")?"I":"R")+"-"+String.format("%08d",(long)row.get(kind));assertEquals(expected,jdbc.queryForObject("SELECT "+(kind.equals("task")?"display_number":"number")+" FROM "+table(kind)+" WHERE "+where,String.class));}
            }
            assertEquals(new com.rowad.orders.OrderNumber((long)row.get("order")).display(),object(get(employee,"/api/v1/orders/"+order).body()).get("number"));
            rows.add(row);return (long)row.get("order");
        });
        for(String kind:KINDS)assertEquals(8,rows.stream().map(r->r.get(kind)).distinct().count());
        evidence("api-concurrent-business",Map.of("workers",8,"rows",rows,"allNamespacesUnique",true,"renderedFiscalDocuments",false));
    }
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"order","invoice","receipt","task"}) @Order(4)
    void databaseRejectsDuplicateBusinessNumbersWithoutChangingHistoricalRows(String kind)throws Exception {
        UUID order=create("CATALOG","115.00",0);long existing=jdbc.queryForObject("SELECT min(number_value) FROM "+table(kind),Long.class);
        String sql;UUID newId=UUID.randomUUID();
        if(kind.equals("order"))sql="INSERT INTO sales_order(id,number_value,created_by,customer_name,customer_phone,pricing_mode,total_before_discount,discount_amount,net_amount,vat_amount,gross_total) VALUES('"+newId+"',"+existing+",'"+creator+"','Duplicate test','0500000000','CATALOG',115,0,100,15,115)";
        else if(kind.equals("task"))sql="INSERT INTO production_task(id,number_value,created_by,title) VALUES('"+newId+"',"+existing+",'"+creator+"','Duplicate test')";
        else if(kind.equals("invoice"))sql="INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,snapshot_json,snapshot_html,template_version) VALUES('"+newId+"','"+order+"',"+existing+",'"+creator+"',CURRENT_TIMESTAMP,'{}','Internal synthetic fixture','numbers-fixture')";
        else sql="INSERT INTO receipt(id,payment_id,order_id,number_value,issued_by,issued_at,snapshot_json,snapshot_html,template_version) VALUES('"+newId+"','"+UUID.randomUUID()+"','"+order+"',"+existing+",'"+cashier+"',CURRENT_TIMESTAMP,'{}','Internal synthetic fixture','numbers-fixture')";
        String before=snapshot("rowad_test_0205");String constraint;
        try(var c=db("rowad_test_0205","rowad_runtime")){
            c.setAutoCommit(false);var e=assertThrows(SQLException.class,()->execute(c,sql));assertEquals("23505",e.getSQLState());
            constraint=((org.postgresql.util.PSQLException)e).getServerErrorMessage().getConstraint();assertEquals(table(kind)+"_number_value_key",constraint);c.rollback();
        }assertEquals(before,snapshot("rowad_test_0205"));evidence("duplicate-"+kind,Map.of("runtimeUser","rowad_runtime","sql",sql,"sqlState","23505","constraint",constraint,"historicalRowsUnchanged",true));
    }
    private String snapshot(String database)throws Exception {
        var value=new LinkedHashMap<String,Object>();
        try(var c=db(database,"rowad_backup")) {
            var tables=new ArrayList<String>();try(var s=c.createStatement();var r=s.executeQuery("SELECT tablename FROM pg_tables WHERE schemaname='public' ORDER BY tablename")){while(r.next())tables.add(r.getString(1));}
            for(String t:tables){assertTrue(t.matches("[a-z_]+"));value.put(t,json.readValue(scalar(c,"SELECT coalesce(jsonb_agg(j ORDER BY j::text),'[]'::jsonb)::text FROM (SELECT to_jsonb(t) j FROM public."+t+" t) rows"),List.class));}
            for(String kind:KINDS)value.put(kind+"_number_seq",json.readValue(scalar(c,"SELECT jsonb_build_object('lastValue',last_value,'isCalled',is_called)::text FROM "+kind+"_number_seq"),Map.class));
        }return json.writeValueAsString(value);
    }
    private void nativeRun(String name,Path tool,List<String> arguments)throws Exception {
        List<String> command=new ArrayList<>();command.add(tool.toRealPath().toString());command.addAll(arguments);
        Files.writeString(root.resolve(name+"-command.json"),json.writeValueAsString(command));
        var builder=new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(root.resolve(name+".log").toFile());builder.environment().keySet().removeIf(k->k.startsWith("PG"));
        var process=builder.start();if(!process.waitFor(120,TimeUnit.SECONDS)){process.destroyForcibly();process.waitFor(30,TimeUnit.SECONDS);fail("Native subprocess timed out: "+name);}
        Files.writeString(root.resolve(name+"-exit.json"),json.writeValueAsString(Map.of("nativeExit",process.exitValue(),"expectedExit",0,"command",command)));assertEquals(0,process.exitValue(),Files.readString(root.resolve(name+".log")));
    }
    @Test @Order(5) void realBackupFreshRestoreAndConcurrentContinuationPreserveHistoricalIdentifiers()throws Exception {
        String destination=restored();Path pg=Path.of(System.getenv("ROWAD_NUMBER_PGBIN")).toRealPath();assertEquals(root.resolve("tools/postgres/pgsql/bin").toRealPath(),pg);
        assertEquals(12,jdbc.queryForObject("SELECT count(*) FROM sales_order",Integer.class));
        for(String table:List.of("invoice","receipt","production_task"))assertEquals(8,jdbc.queryForObject("SELECT count(*) FROM "+table,Integer.class));
        // Deliberate committed allocations without rows represent rollback/deletion/unused gaps.
        for(String kind:KINDS)try(var c=db("rowad_test_0205","rowad_runtime")){for(int i=0;i<5;i++)allocate(c,kind);}
        String before=snapshot("rowad_test_0205");Files.writeString(root.resolve("source-before-dump.json"),before);
        Path dump=root.resolve("number-recovery.dump");nativeRun("numbers-backup",pg.resolve("pg_dump.exe"),List.of("-h","127.0.0.1","-p","55435","-U","rowad_backup","-d","rowad_test_0205","--format=custom","--file",dump.toString()));
        assertEquals("PGDMP",new String(Files.readAllBytes(dump),0,5,java.nio.charset.StandardCharsets.US_ASCII));
        try(var c=db("rowad_test_0205","postgres")){execute(c,"CREATE DATABASE "+destination+" OWNER rowad_migrator");execute(c,"REVOKE ALL ON DATABASE "+destination+" FROM PUBLIC");execute(c,"GRANT CONNECT ON DATABASE "+destination+" TO rowad_runtime,rowad_backup");}
        try(var c=db(destination,"rowad_migrator")){assertEquals("0",scalar(c,"SELECT count(*) FROM pg_class WHERE relnamespace='public'::regnamespace AND relkind IN('r','S')"));}
        nativeRun("numbers-restore",pg.resolve("pg_restore.exe"),List.of("--exit-on-error","--no-owner","--role=rowad_migrator","-h","127.0.0.1","-p","55435","-U","rowad_migrator","-d",destination,dump.toString()));
        String after=snapshot(destination);Files.writeString(root.resolve("restored-before-allocation.json"),after);assertEquals(before,after);assertEquals(before,snapshot("rowad_test_0205"));
        nativeRun("numbers-production-state-inspection",Path.of(System.getenv("ROWAD_NUMBER_PWSH")),List.of("-NoProfile","-NonInteractive","-File",root.resolve("source/tests/release/number-sequence-state-probe.ps1").toString(),"-FixtureRoot",root.toString(),"-RunId",System.getenv("ROWAD_NUMBER_ALLOCATION_RUN_ID"),"-Database",destination));
        var saved=json.readValue(after,Map.class);var continuation=new LinkedHashMap<String,Object>();
        for(String kind:KINDS){long cutoff=((Number)((Map<?,?>)saved.get(kind+"_number_seq")).get("lastValue")).longValue();
            List<Long> values=concurrent(32,i->{try(var c=db(destination,"rowad_runtime")){return allocate(c,kind);}});assertTrue(values.stream().allMatch(v->v>cutoff));
            assertEquals(cutoff+1,Collections.min(values));assertEquals(cutoff+32,Collections.max(values));
            // Simulated external allocations after the selected backup cutoff require explicit reservation.
            long external;try(var c=db("rowad_test_0205","rowad_runtime")){external=allocate(c,kind)+100;}
            long reservation=Math.max(Collections.max(values),external)+20;
            try(var c=db(destination,"rowad_migrator")){execute(c,"SELECT setval('"+kind+"_number_seq',"+reservation+",true)");}
            long reservedNext;try(var c=db(destination,"rowad_runtime")){reservedNext=allocate(c,kind);}assertEquals(reservation+1,reservedNext);
            continuation.put(kind,Map.of("cutoffAllocatedHighWater",cutoff,"restoredConcurrentValues",values,"simulatedExternalHighWater",external,"syntheticReservation",reservation,"firstAfterReservation",reservedNext));
        }
        var finalState=json.readValue(snapshot(destination),Map.class);for(String key:(Set<String>)saved.keySet())if(!key.endsWith("_number_seq"))assertEquals(saved.get(key),finalState.get(key),key);
        Files.writeString(root.resolve("restored-after-allocation.json"),json.writeValueAsString(finalState));
        // Persist a genuine four-namespace business transaction after reservation,
        // using current constraints and an already restored design reference.
        UUID newOrder=UUID.randomUUID(),line=UUID.randomUUID(),invoice=UUID.randomUUID(),payment=UUID.randomUUID(),receipt=UUID.randomUUID(),task=UUID.randomUUID();
        var newNumbers=new LinkedHashMap<String,Object>();
        try(var c=db(destination,"rowad_runtime")){
            c.setAutoCommit(false);for(String kind:KINDS){long value=allocate(c,kind);assertEquals(((Number)((Map<?,?>)continuation.get(kind)).get("firstAfterReservation")).longValue()+1,value);newNumbers.put(kind,value);}
            execute(c,"INSERT INTO sales_order(id,number_value,created_by,customer_name,customer_phone,pricing_mode,total_before_discount,discount_amount,net_amount,vat_amount,gross_total) VALUES('"+newOrder+"',"+newNumbers.get("order")+",'"+creator+"','Recovered continuation','0500000000','CATALOG',115,0,100,15,115)");
            execute(c,"INSERT INTO order_line(id,order_id,position,catalog_item_id,category_id,category_code_snapshot,category_name_snapshot,kind_snapshot,name_snapshot,unit_snapshot,catalog_price_gross_snapshot,applied_unit_price_gross,quantity,vat_rate_pct,gross_before_discount,discount_amount,net_amount,vat_amount,gross_after_discount,manual_price_used) VALUES('"+line+"','"+newOrder+"',1,'"+item+"','00000000-0000-4000-8000-000000000001','PRINTING','الطباعة','PRODUCT','Recovered item','قطعة',115,115,1,15,115,0,100,15,115,false)");
            execute(c,"INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,snapshot_json,snapshot_html,template_version) VALUES('"+invoice+"','"+newOrder+"',"+newNumbers.get("invoice")+",'"+creator+"',CURRENT_TIMESTAMP,'{\"isolatedRecoveryFixture\":true}','Internal synthetic recovery fixture','numbers-fixture')");
            execute(c,"UPDATE sales_order SET invoice_id='"+invoice+"' WHERE id='"+newOrder+"'");
            execute(c,"INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,net_amount,vat_amount,gross_amount) VALUES('"+payment+"','"+newOrder+"','"+cashier+"',CURRENT_TIMESTAMP,4.35,0.65,5.00)");
            execute(c,"INSERT INTO receipt(id,payment_id,order_id,invoice_id,number_value,issued_by,issued_at,snapshot_json,snapshot_html,template_version) VALUES('"+receipt+"','"+payment+"','"+newOrder+"','"+invoice+"',"+newNumbers.get("receipt")+",'"+cashier+"',CURRENT_TIMESTAMP,'{\"isolatedRecoveryFixture\":true}','Internal synthetic recovery fixture','numbers-fixture')");
            execute(c,"UPDATE sales_order SET status='PARTIALLY_PAID',version=version+1 WHERE id='"+newOrder+"'");
            execute(c,"INSERT INTO production_task(id,number_value,created_by,title) VALUES('"+task+"',"+newNumbers.get("task")+",'"+creator+"','Recovered numbered task')");
            UUID designId=UUID.randomUUID();Path designFile=root.resolve("recovered-design-"+designId+".pdf");byte[] designBytes=("%PDF-1.7\nIsolated recovered design "+designId+"\n%%EOF\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);Files.write(designFile,designBytes);
            String design=designId.toString(),designHash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(designBytes));
            execute(c,"INSERT INTO file_object(id,storage_key,original_name,byte_size,mime_classification,sha256,uploader_id,verified_at) VALUES('"+design+"','"+UUID.randomUUID()+"','recovered-design.pdf',"+designBytes.length+",'application/pdf','"+designHash+"','"+creator+"',CURRENT_TIMESTAMP)");
            execute(c,"INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position) VALUES('"+task+"','"+design+"','"+creator+"','DESIGN',1)");
            execute(c,"INSERT INTO task_order_line(task_id,order_line_id,position) VALUES('"+task+"','"+line+"',1)");c.commit();
        }
        var committed=json.readValue(snapshot(destination),Map.class);
        for(String kind:KINDS){String t=table(kind);var rows=(List<Map<String,Object>>)committed.get(t);long value=((Number)newNumbers.get(kind)).longValue();assertEquals(1,rows.stream().filter(row->((Number)row.get("number_value")).longValue()==value).count());}
        // Every pre-existing row must remain byte-for-byte JSON equivalent;
        // newly created rows are allowed only in tables affected by this write.
        for(String key:(Set<String>)saved.keySet())if(!key.endsWith("_number_seq"))assertTrue(((List<?>)committed.get(key)).containsAll((List<?>)saved.get(key)),key);
        Files.writeString(root.resolve("restored-after-business-continuation.json"),json.writeValueAsString(committed));
        evidence("restored-business-continuation",Map.of("numbers",newNumbers,"orderId",newOrder,"invoiceId",invoice,"receiptId",receipt,"taskId",task,"runtimeUser","rowad_runtime","historicalRowsPreserved",true,"syntheticDocumentsNotFiscal",true));
        evidence("recovery",Map.of("database",destination,"wholeTableDataEqualBeforeAndAfter",true,"dumpSha256",HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(dump))),"continuation",continuation,"syntheticOperatorReservation",true,"productionHostRestoreRun",false));
    }
    private UUID create(String mode,String gross,int discount)throws Exception {var line=new LinkedHashMap<String,Object>();line.put("catalogItemId",item);line.put("catalogVersion",0);line.put("quantity","1.000");if(mode.equals("MANUAL"))line.put("unitPriceGross",gross);var body=Map.of("customerName",prefix+"customer","customerPhone","0512345678","pricingMode",mode,"discountPercent",discount,"items",List.of(line));var response=send(login("creator"),"POST","/api/v1/orders",body,null);assertStatus(response,201);return UUID.fromString(object(response.body()).get("id").toString());}
    private Map<String,Object> taskBody(UUID order)throws Exception {UUID line=jdbc.queryForObject("SELECT id FROM order_line WHERE order_id=? ORDER BY position LIMIT 1",UUID.class,order);SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(new SessionActor(creator,0),null,List.of()));UUID upload;try{upload=uploads.stage(new MockMultipartFile("file","design.pdf","application/pdf",("%PDF-1.7\n"+UUID.randomUUID()+"\n%%EOF\n").getBytes(java.nio.charset.StandardCharsets.UTF_8))).uploadId();}finally{SecurityContextHolder.clearContext();}return Map.of("title","مهمة مرتبطة معزولة","description","تفاصيل","conditions","شروط","attachments",List.of(Map.of("uploadId",upload,"kind","DESIGN","position",1,"orderLineId",line)),"orderId",order,"orderLineIds",List.of(line),"deliveryHours",24);}
    private UUID createTask(UUID order)throws Exception {var response=send(login("creator"),"POST","/api/v1/tasks",taskBody(order),null);assertStatus(response,201);return UUID.fromString(object(response.body()).get("id").toString());}
    private UUID user(String suffix,String code){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES (?,?,?,'مستخدم مراجعة معزول',?,false)",id,prefix+suffix,prefix+suffix,passwords.hash(password.toCharArray()));jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role WHERE code=?",UUID.randomUUID(),id,code);fixtureUsers.add(id);return id;}
    private void record(String method,String path,HttpResponse<byte[]> response){requests.add(Map.of("method",method,"path",path,"status",response.statusCode()));}
    private HttpClient client()throws Exception {KeyStore trust=KeyStore.getInstance("PKCS12");try(var input=Files.newInputStream(keyStore)){trust.load(input,TLS_PASSWORD.toCharArray());}var factory=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());factory.init(trust);SSLContext tls=SSLContext.getInstance("TLS");tls.init(null,factory.getTrustManagers(),null);return HttpClient.newBuilder().sslContext(tls).cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(10)).build();}
    private HttpClient login(String suffix)throws Exception {var client=client();assertStatus(send(client,"POST","/api/v1/auth/login",Map.of("username",prefix+suffix,"password",password),null),200);return client;}
    private HttpResponse<byte[]> send(HttpClient client,String method,String path,Map<String,?> body,Long version)throws Exception {var response=client.send(request(client,method,path,body,version),HttpResponse.BodyHandlers.ofByteArray());if(!path.startsWith("/api/v1/auth/"))record(method,path,response);return response;}
    private HttpRequest request(HttpClient client,String method,String path,Map<String,?> body,Long version)throws Exception {var csrf=get(client,"/api/v1/auth/csrf");assertStatus(csrf,200);var token=object(csrf.body());String base="https://127.0.0.1:"+port;var builder=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(45)).header(token.get("headerName").toString(),token.get("token").toString()).header("Origin",base).header("Idempotency-Key",UUID.randomUUID().toString()).header("Content-Type","application/json");if(version!=null)builder.header("If-Match","\""+version+"\"");return builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();}
    private HttpResponse<byte[]> get(HttpClient client,String path)throws Exception {var response=client.send(HttpRequest.newBuilder(URI.create("https://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(30)).GET().build(),HttpResponse.BodyHandlers.ofByteArray());if(!path.startsWith("/api/v1/auth/"))record("GET",path,response);return response;}
    @SuppressWarnings("unchecked") private Map<String,Object> object(byte[] bytes){return json.readValue(bytes,Map.class);}
    private void assertStatus(HttpResponse<byte[]> response,int status){assertEquals(status,response.statusCode(),()->response.statusCode()+" "+new String(response.body(),java.nio.charset.StandardCharsets.UTF_8));}
}

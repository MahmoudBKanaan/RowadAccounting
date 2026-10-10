package com.rowad.reporting;

import com.rowad.documents.render.LocalPdfRenderer;
import com.rowad.identity.SessionActor;
import com.rowad.operations.LocalWorkRegistry;
import com.rowad.operations.BusinessRuleException;
import com.rowad.testing.DisposableDatabaseGuard;
import java.nio.file.*;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.anyString;

/** Real PostgreSQL state transitions and real native timeout/cancellation; no H2. */
@SpringBootTest @ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named="ROWAD_DB_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS) @Timeout(150)
class ReportExportLifecycleIntegrationTests {
    static final String SCHEMA="rowad_export_lifecycle_"+UUID.randomUUID().toString().replace("-","");
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry r)throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        try(Connection c=connection();Statement s=c.createStatement()){s.execute("CREATE SCHEMA "+SCHEMA);s.execute("GRANT USAGE ON SCHEMA "+SCHEMA+" TO rowad_runtime");}
        String url=System.getenv("ROWAD_DB_URL")+"?currentSchema="+SCHEMA;
        r.add("spring.datasource.url",()->url);r.add("spring.flyway.url",()->url);r.add("spring.flyway.schemas",()->SCHEMA);r.add("spring.flyway.default-schema",()->SCHEMA);
        r.add("ROWAD_RENDERER_JAR",()->""); // Scheduled worker cannot race controlled test claims.
    }
    static Connection connection()throws Exception{return DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),System.getenv("ROWAD_DB_MIGRATION_USER"),System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));}
    @Autowired JdbcTemplate jdbc; @Autowired ReportExportService exports; @Autowired ReportJobRepository jobs;
    @Autowired ReportRegistry registry; @Autowired ObjectMapper json; @Autowired LocalWorkRegistry local;
    @Autowired ReportDatasetExpiry expiry;
    @TempDir Path directory;
    UUID manager;final Map<String,Object> evidence=new LinkedHashMap<>();
    @BeforeAll void seed(){manager=UUID.randomUUID();String u="export"+manager.toString().replace("-","");jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES (?,?,?,'اختبار تصدير','test',false)",manager,u,u);jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role WHERE code='SYSTEM_MANAGER'",UUID.randomUUID(),manager);}
    @BeforeEach void reset(){DisposableDatabaseGuard.verifyEnvironmentAndServer();jdbc.update("DELETE FROM report_job");actor();}
    void actor(){SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new SessionActor(manager,0),"test",List.of()));}
    @AfterEach void clear(){SecurityContextHolder.clearContext();assertEquals(0,local.activeCount());}
    @AfterAll void close()throws Exception{DisposableDatabaseGuard.verifyEnvironmentAndServer();try(Connection c=connection();Statement s=c.createStatement()){s.execute("DROP SCHEMA "+SCHEMA+" CASCADE");}String out=System.getenv("ROWAD_TEST_EVIDENCE_DIR");if(out!=null){Files.createDirectories(Path.of(out));Files.writeString(Path.of(out,"report-export-lifecycle.json"),json.writeValueAsString(evidence));}}
    UUID create(){return exports.create("order-register",Map.of("dateBasis","creation"),UUID.randomUUID().toString()).resourceId();}
    String state(UUID id){return jdbc.queryForObject("SELECT state FROM report_job WHERE id=?",String.class,id);}
    void due(UUID id){jdbc.update("UPDATE report_job SET next_attempt_at=clock_timestamp()-interval '1 second' WHERE id=?",id);}
    void expireLease(UUID id){java.util.concurrent.locks.LockSupport.parkNanos(1_500_000_000L);jdbc.update("UPDATE report_job SET lease_expires_at=clock_timestamp()-interval '0.1 seconds' WHERE id=?",id);}
    ReportJobWorker worker(LocalPdfRenderer renderer,ReportArtifactStore store){return new ReportJobWorker(jobs,store,new ReportPdfWriter(jdbc,json,registry,renderer),renderer,local);}
    LocalPdfRenderer success(){LocalPdfRenderer r=mock(LocalPdfRenderer.class);when(r.isConfigured()).thenReturn(true);when(r.renderReportHtml(anyString())).thenReturn("%PDF-1.7\nsynthetic renderer result\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));return r;}

    @Test void fiveAttemptsHaveBoundedBackoffAndTerminalFailureWithoutResetOnReplay(){
        String key=UUID.randomUUID().toString();UUID id=exports.create("order-register",Map.of("dateBasis","creation"),key).resourceId();List<Integer> delays=new ArrayList<>();
        for(int attempt=1;attempt<=5;attempt++){ReportJobRepository.Claim c=jobs.claimNext("qualification");assertEquals(id,c.id());assertEquals(attempt,c.attempts());assertTrue(jobs.fail(c,"REPORT_RENDER_FAILED"));assertEquals(attempt==5?"FAILED":"RETRY",state(id));if(attempt<5){int expected=new int[]{5,30,120,600}[attempt-1];double seconds=jdbc.queryForObject("SELECT extract(epoch FROM next_attempt_at-clock_timestamp()) FROM report_job WHERE id=?",Double.class,id);assertTrue(seconds>expected-2&&seconds<=expected);delays.add(expected);assertNull(jobs.claimNext("too-early"));due(id);}}
        assertNull(jobs.claimNext("sixth"));assertEquals(id,exports.create("order-register",Map.of("dateBasis","creation"),key).resourceId());assertEquals("FAILED",state(id));assertNotEquals(id,create());evidence.put("backoffSeconds",delays);evidence.put("maximumAttempts",5);
    }
    @Test void expiredClaimsCannotProgressCompleteOrOverwriteAReclaimedJob()throws Exception{
        UUID id=create();var first=jobs.claimNext("first");assertTrue(jobs.progress(first,50));assertTrue(jobs.progress(first,10));assertEquals(50,jdbc.queryForObject("SELECT progress_pct FROM report_job WHERE id=?",Integer.class,id));expireLease(id);assertFalse(jobs.progress(first,60));var result=new ReportPdfWriter.Result(directory.resolve("unused.pdf"),"application/pdf",1,0,16,"a".repeat(64));assertFalse(jobs.complete(first,first.token(),result));var second=jobs.claimNext("second");assertEquals(2,second.attempts());assertNotEquals(first.token(),second.token());assertFalse(jobs.fail(first,"REPORT_RENDER_FAILED"));assertFalse(jobs.complete(first,first.token(),result));assertTrue(jobs.complete(second,second.token(),result));assertEquals("READY",state(id));evidence.put("staleClaimFenced",true);
    }
    @Test void eightConcurrentDatabaseWorkersClaimOneJobExactlyOnce()throws Exception{
        UUID id=create();try(var pool=Executors.newFixedThreadPool(8)){var start=new CountDownLatch(1);List<Future<ReportJobRepository.Claim>> fs=new ArrayList<>();for(int n=0;n<8;n++){final int i=n;fs.add(pool.submit(()->{start.await();return jobs.claimNext("race-"+i);}));}start.countDown();List<ReportJobRepository.Claim> won=new ArrayList<>();for(var f:fs){var c=f.get(15,TimeUnit.SECONDS);if(c!=null)won.add(c);}assertEquals(1,won.size());assertEquals(id,won.getFirst().id());assertEquals(1,won.getFirst().attempts());}evidence.put("concurrentWorkers",8);evidence.put("claimWinners",1);
    }
    @Test void expiredDatasetsFailWithoutRenderingAndActiveLeaseDefersDeletion(){
        UUID id=create();jdbc.update("UPDATE report_job_dataset SET created_at=created_at-interval '25 hours',discard_after=discard_after-interval '25 hours' WHERE job_id=?",id);assertNull(jobs.claimNext("expired"));assertEquals("FAILED",state(id));assertEquals("REPORT_DATASET_EXPIRED",jdbc.queryForObject("SELECT last_error_code FROM report_job WHERE id=?",String.class,id));assertEquals(1,expiry.discardExpired());
        UUID active=create();var c=jobs.claimNext("live");jdbc.update("UPDATE report_job_dataset SET created_at=created_at-interval '25 hours',discard_after=discard_after-interval '25 hours' WHERE job_id=?",active);assertEquals(0,expiry.discardExpired());assertEquals("RUNNING",state(active));expireLease(active);assertEquals(1,expiry.discardExpired());assertEquals("FAILED",state(active));assertFalse(jobs.progress(c,1));evidence.put("datasetExpiryAndActiveLease",true);
    }
    @Test void realNinetySecondNativeTimeoutDoesNotPublishAndAutomaticRetryUsesSameDataset()throws Exception{
        UUID id=create();String before=jdbc.queryForObject("SELECT manifest_json::text FROM report_job_dataset WHERE job_id=?",String.class,id);Path jar=Path.of(System.getenv("ROWAD_TEST_FAULT_JAR"));assertTrue(Files.isRegularFile(jar));ReportArtifactStore store=new ReportArtifactStore(directory.toString());long start=System.nanoTime();
        try(var renderer=new LocalPdfRenderer(jar.toString())){assertTrue(worker(renderer,store).processOne());}
        long ms=Duration.ofNanos(System.nanoTime()-start).toMillis();assertTrue(ms>=89_000&&ms<115_000,"Actual deadline elapsed "+ms);assertEquals("RETRY",state(id));assertEquals("REPORT_RENDER_FAILED",jdbc.queryForObject("SELECT last_error_code FROM report_job WHERE id=?",String.class,id));try(var files=Files.list(directory)){assertEquals(0,files.count());}assertEquals(before,jdbc.queryForObject("SELECT manifest_json::text FROM report_job_dataset WHERE job_id=?",String.class,id));due(id);assertTrue(worker(success(),store).processOne());assertEquals("READY",state(id));assertEquals(2,jobs.view(id,manager).attempts());assertTrue(Files.isRegularFile(store.destination(jobs.view(id,manager).storageKey(),"application/pdf")));evidence.put("realTimeoutElapsedMs",ms);evidence.put("retrySameDataset",true);evidence.put("retrySuccessRenderer","controlled valid bytes; real Chromium qualified through HTTPS module");
    }
    @Test void interruptingActualRendererCallerTerminatesChildAndLeavesDurableRecoveryPath()throws Exception{
        UUID id=create();String jar=System.getenv("ROWAD_TEST_FAULT_JAR");ReportArtifactStore store=new ReportArtifactStore(directory.toString());AtomicReference<Throwable> failure=new AtomicReference<>();Set<ProcessHandle> children=new HashSet<>();
        Path marker=Path.of(System.getenv("ROWAD_TEST_FAULT_READY"));Files.deleteIfExists(marker);
        try(var renderer=new LocalPdfRenderer(jar)){
            Thread t=new Thread(()->{try{worker(renderer,store).processOne();}catch(Throwable ex){failure.set(ex);}});t.start();
            try{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);while(!Files.exists(marker)&&System.nanoTime()<end)Thread.sleep(20);assertTrue(Files.exists(marker),"Controlled child consumed all input and signalled readiness");
                ProcessHandle child=ProcessHandle.of(Long.parseLong(Files.readString(marker))).orElseThrow();children.add(child);assertEquals(ProcessHandle.current().pid(),child.parent().orElseThrow().pid());t.interrupt();t.join(10_000);assertFalse(t.isAlive(),"Interrupted report caller returns within ten seconds");for(var p:children){p.onExit().get(5,TimeUnit.SECONDS);assertFalse(p.isAlive(),"Controlled renderer child is terminated");}
                assertNotEquals("READY",state(id));String interruptedState=state(id);if("RUNNING".equals(interruptedState)){expireLease(id);assertNotNull(jobs.claimNext("recovery"));assertEquals(2,jobs.view(id,manager).attempts());}else{assertEquals("RETRY",interruptedState);due(id);assertTrue(worker(success(),store).processOne());assertEquals("READY",state(id));}evidence.put("cancelledCallerChildTerminated",true);evidence.put("interruptState",interruptedState);evidence.put("interruptFailureClass",failure.get()==null?"none":failure.get().getClass().getSimpleName());
            }finally{t.interrupt();t.join(10_000);for(var child:children)if(child.isAlive())child.destroyForcibly();}
        }
    }
    @Test void emptyExportMustRespectTheSameQueuedByteLimitAsNonemptyExport(){
        for(int n=0;n<4;n++)create();jdbc.update("UPDATE report_job_dataset SET byte_count=134217728");long count=jdbc.queryForObject("SELECT count(*) FROM report_job",Long.class);
        try{BusinessRuleException failure=assertThrows(BusinessRuleException.class,this::create,"C102-Q01: empty export bypasses the 512 MiB queued-byte limit");assertEquals("REPORT_DATASET_TOO_LARGE",failure.code());assertEquals(count,jdbc.queryForObject("SELECT count(*) FROM report_job",Long.class));}
        finally{evidence.put("queuedByteBoundary",536870912L);evidence.put("emptyExportExtraJobs",jdbc.queryForObject("SELECT count(*) FROM report_job",Long.class)-count);evidence.put("quotaByteAccounting","synthetic metadata boundary; no physical 512 MiB saturation");}
    }
}

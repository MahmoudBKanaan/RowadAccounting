package com.rowad.operations;

import com.rowad.notifications.EventRetentionWorker;
import com.rowad.notifications.EventReplayService;
import com.rowad.reporting.ReportArtifactStore;
import com.rowad.reporting.ReportDatasetExpiry;
import com.rowad.reporting.ReportJobRepository;
import com.rowad.tasks.files.FileCleanupWorker;
import com.rowad.tasks.files.FileStore;
import com.rowad.tasks.files.FilenamePolicy;
import com.rowad.tasks.files.TemporaryUploadService;
import com.rowad.tasks.files.UploadPolicy;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Calls real workers/JDBC/files without starting Spring or a Rowad server. Launcher owns the whole fresh DB. */
@EnabledIfEnvironmentVariable(named="ROWAD167_JDBC_URL",matches=".+")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class LifecycleMaintenance167Tests {
    static JdbcTemplate jdbc;
    static DataSourceTransactionManager manager;
    static TransactionTemplate transactions;
    static BusinessMutationInterceptor mutations;
    static LocalWorkRegistry work;
    static Path root;
    static UUID user;
    static Instant now;
    static Clock clock;

    @BeforeAll static void initialize() throws Exception {
        String url=System.getenv("ROWAD167_JDBC_URL"), nonce=System.getenv("ROWAD167_NONCE");
        assertTrue(url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/rowad_ops167_[a-f0-9]{32}"));
        root=Path.of(System.getenv("ROWAD167_ROOT")).toAbsolutePath();
        assertTrue(root.toString().matches("C:\\\\RowadBuildCache\\\\disposable\\\\operations-167\\\\[a-f0-9]{32}"));
        assertEquals("ROWAD_OPERATIONS167_DISPOSABLE_V1",Files.readString(root.resolve("ROWAD_OPERATIONS167_DISPOSABLE.marker")).trim());
        var data=new DriverManagerDataSource(url,"postgres","");
        jdbc=new JdbcTemplate(data);
        assertEquals(nonce,jdbc.queryForObject("SELECT nonce FROM rowad167_fixture_guard",String.class));
        assertEquals(0L,jdbc.queryForObject("SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name<>'rowad167_fixture_guard'",Long.class));
        jdbc.execute("CREATE ROLE rowad_runtime;CREATE ROLE rowad_migrator;");
        // Marker exists before migration, so baseline deliberately admits only this owned fresh database.
        Flyway.configure().dataSource(data).baselineOnMigrate(true).baselineVersion("0").locations("classpath:db/migration").load().migrate();
        manager=new DataSourceTransactionManager(data);transactions=new TransactionTemplate(manager);
        mutations=new BusinessMutationInterceptor(jdbc);work=new LocalWorkRegistry(jdbc);
        now=jdbc.queryForObject("SELECT clock_timestamp()",Timestamp.class).toInstant();
        clock=Clock.fixed(now,ZoneOffset.UTC);
        user=UUID.randomUUID();
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,password_hash) VALUES (?,?,?,?,?)",
                user,"fixture167","fixture167","Disposable fixture","not-a-login-credential");
    }
    static long count(String table) { return jdbc.queryForObject("SELECT count(*) FROM "+table,Long.class); }
    static void envelope(String state, Instant created, Instant expires) {
        jdbc.update("INSERT INTO idempotency_record(id,actor_user_id,operation,idempotency_key,request_hash,state,created_at,expires_at,result_code,completed_at) VALUES (?,?,?,?,?,?,?,?,?,?)",
                UUID.randomUUID(),user,"orders.create",UUID.randomUUID().toString(),"a".repeat(64),state,
                Timestamp.from(created),Timestamp.from(expires),state.equals("COMPLETED")?201:null,
                state.equals("COMPLETED")?Timestamp.from(created.plusSeconds(1)):null);
    }
    @Test @Order(1) void idempotencyExpiryIsBoundedMaintenanceAwareAndSkipsLockedOrInProgressRecords() throws Exception {
        for(int n=0;n<502;n++) envelope("COMPLETED",now.minusSeconds(172800),now.minusSeconds(86400));
        envelope("COMPLETED",now,now.plusSeconds(86400));
        envelope("IN_PROGRESS",now.minusSeconds(172800),now.minusSeconds(86400));
        var worker=new IdempotencyExpiryWorker(jdbc,transactions,mutations,work);
        jdbc.update("UPDATE maintenance_state SET phase='PREPARING',business_writes_blocked=true,lease_token=?,owner_id='fixture',heartbeat_at=clock_timestamp(),lease_expires_at=clock_timestamp()+interval '5 minutes' WHERE singleton_id=1",UUID.randomUUID());
        assertEquals(0,worker.runOnce());assertEquals(504,count("idempotency_record"));
        jdbc.update("UPDATE maintenance_state SET phase='IDLE',business_writes_blocked=false,lease_token=NULL,owner_id=NULL,heartbeat_at=NULL,lease_expires_at=NULL WHERE singleton_id=1");
        try(var connection=Objects.requireNonNull(jdbc.getDataSource()).getConnection()) {
            connection.setAutoCommit(false);
            try(var statement=connection.createStatement()) {statement.execute("SELECT id FROM idempotency_record WHERE state='COMPLETED' AND expires_at<clock_timestamp() LIMIT 1 FOR UPDATE");}
            assertEquals(500,worker.runOnce()); assertEquals(1,worker.runOnce());assertEquals(0,worker.runOnce());
            connection.rollback();
        }
        assertEquals(1,worker.runOnce());assertEquals(2,count("idempotency_record"));
        assertEquals(1L,jdbc.queryForObject("SELECT count(*) FROM idempotency_record WHERE state='IN_PROGRESS'",Long.class));
        assertEquals(0,work.activeCount());
    }
    @Test @Order(2) void deliveryRetentionDeletesOnlyExpiredDeliveryFactsAndKeepsReplayWatermark() {
        UUID role=jdbc.queryForObject("SELECT id FROM app_role WHERE code='TECHNICIAN'",UUID.class);
        for(int n=0;n<501;n++) jdbc.update("INSERT INTO domain_event(event_type,entity_id,entity_version,recipient_scope,recipient_role_id,created_at) VALUES ('TASK_CREATED',?,0,'ROLE',?,?)",UUID.randomUUID(),role,Timestamp.from(now.minusSeconds(8*86400)));
        long boundary=jdbc.queryForObject("INSERT INTO domain_event(event_type,entity_id,entity_version,recipient_scope,recipient_role_id,created_at) VALUES ('TASK_CREATED',?,0,'ROLE',?,?) RETURNING event_id",Long.class,UUID.randomUUID(),role,Timestamp.from(now.minusSeconds(7*86400)));
        var retention=new EventRetentionWorker(jdbc,transactions,mutations,work,clock);
        assertEquals(500,retention.runOnce());assertEquals(1,retention.runOnce());assertEquals(0,retention.runOnce());
        assertEquals(1,count("domain_event"));assertEquals(1,count("event_dispatch"));
        assertEquals(boundary-1,jdbc.queryForObject("SELECT deleted_through_event_id FROM event_retention_state",Long.class));
        assertTrue(new EventReplayService(jdbc).position("0").gap());
    }
    @Test @Order(3) void reportExpiryPreservesLiveLeaseAndCurrentArtifactAndCleansOldOrphans() throws Exception {
        var jobs=new ReportJobRepository(jdbc,mutations,manager);
        var artifacts=new ReportArtifactStore(root.resolve("reports").toString());
        UUID expired=report("READY",now.minusSeconds(2*86400),now.minusSeconds(86400));
        UUID current=report("READY",now.minusSeconds(3600),now.plusSeconds(82800));
        UUID pending=report("PENDING",now.minusSeconds(2*86400),null);
        UUID running=report("RUNNING",now.minusSeconds(2*86400),null);
        UUID dead=report("RUNNING",now.minusSeconds(2*86400),null);
        jdbc.update("UPDATE report_job SET lease_expires_at=clock_timestamp()-interval '1 minute' WHERE id=?",dead);
        for(UUID id:List.of(pending,running,dead)) {
            jdbc.update("INSERT INTO report_job_dataset(job_id,manifest_json,row_count,byte_count,part_count,created_at,discard_after) VALUES (?,'{}',1,1,1,?,?)",id,Timestamp.from(now.minusSeconds(2*86400)),Timestamp.from(now.minusSeconds(86400)));
            jdbc.update("INSERT INTO report_job_dataset_part VALUES (?,0,'[{}]',1)",id);
        }
        Path expiredFile=artifacts.newDestination(expired),currentFile=artifacts.newDestination(current);
        Files.writeString(expiredFile,"expired");Files.writeString(currentFile,"retained");
        UUID orphan=UUID.randomUUID();Path orphanFile=artifacts.newDestination(orphan);Files.writeString(orphanFile,"orphan");
        Files.setLastModifiedTime(orphanFile,FileTime.from(now.minusSeconds(2*86400)));
        Path unknown=orphanFile.getParent().resolve("permanent-not-a-report.pdf");Files.writeString(unknown,"preserve");
        new ReportDatasetExpiry(jdbc,mutations,manager,jobs,artifacts,work).scheduled();
        assertEquals("EXPIRED",jdbc.queryForObject("SELECT state FROM report_job WHERE id=?",String.class,expired));
        assertFalse(Files.exists(expiredFile));assertTrue(Files.exists(currentFile));assertFalse(Files.exists(orphanFile));assertTrue(Files.exists(unknown));
        assertEquals("RUNNING",jdbc.queryForObject("SELECT state FROM report_job WHERE id=?",String.class,running));
        assertEquals("FAILED",jdbc.queryForObject("SELECT state FROM report_job WHERE id=?",String.class,dead));
        assertEquals(1,count("report_job_dataset"));assertEquals(1,count("report_job_dataset_part"));
    }
    static UUID report(String state,Instant created,Instant expires) {
        UUID id=UUID.randomUUID();boolean ready=state.equals("READY"),running=state.equals("RUNNING");
        jdbc.update("INSERT INTO report_job(id,requester_id,report_type,filters_json,as_of,state,attempts,progress_pct,next_attempt_at,claimed_at,claim_token,lease_expires_at,worker_id,result_storage_key,result_sha256,result_byte_size,result_part_count,result_media_type,completed_at,expires_at,created_at,updated_at) VALUES (?,?,'ORDER_REGISTER','{}',?,?,1,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id,user,Timestamp.from(created),state,ready?100:0,state.equals("PENDING")?Timestamp.from(created):null,
                running?Timestamp.from(created.plusSeconds(1)):null,running?UUID.randomUUID():null,running?Timestamp.from(now.plusSeconds(3600)):null,running?"fixture":null,
                ready?id:null,ready?"a".repeat(64):null,ready?1L:null,ready?1:null,ready?"application/pdf":null,
                ready?Timestamp.from(expires.minusSeconds(86400)):null,expires==null?null:Timestamp.from(expires),Timestamp.from(created),Timestamp.from(now));
        return id;
    }
    @Test @Order(4) void temporaryUploadsExpireButTaskComplaintAndActiveStreamBytesRemain() throws Exception {
        Path filesRoot=root.resolve("uploads");var files=new FileStore(filesRoot.toString(),"",new UploadPolicy(""),new FilenamePolicy());
        var uploads=mock(TemporaryUploadService.class, invocation ->
                "isStagingActive".equals(invocation.getMethod().getName()) ? true : RETURNS_DEFAULTS.answer(invocation));
        UUID task=UUID.randomUUID(),complaint=UUID.randomUUID();
        UUID active=UUID.randomUUID(),activeStage=UUID.randomUUID(),futureStage=UUID.randomUUID();
        List<UUID> retainedKeys=new ArrayList<>();
        var fixtureTransaction=manager.getTransaction(new org.springframework.transaction.support.DefaultTransactionDefinition());
        try {
        jdbc.update("INSERT INTO production_task(id,number_value,created_by,title) VALUES (?,900001,?,'fixture')",task,user);
        jdbc.update("INSERT INTO complaint(id,submitted_by,anonymous,type_code,title,body) VALUES (?,?,false,'OTHER','fixture','fixture')",complaint,user);
        for(String owner:List.of("task","complaint","none")) {
            UUID file=UUID.randomUUID(),key=UUID.randomUUID(),stage=UUID.randomUUID();
            jdbc.update("INSERT INTO file_object(id,storage_key,original_name,byte_size,mime_classification,sha256,uploader_id,created_at,verified_at) VALUES (?,?,'fixture.pdf',1,'application/pdf',?,?,?,?)",file,key,"a".repeat(64),user,Timestamp.from(now.minusSeconds(86401)),Timestamp.from(now));
            jdbc.update("INSERT INTO temporary_upload(id,token,uploader_id,storage_key,final_storage_key,state,byte_size,file_id,created_at,expires_at) VALUES (?,?,?,?,?,'VERIFIED',1,?,?,?)",UUID.randomUUID(),UUID.randomUUID(),user,stage,key,file,Timestamp.from(now.minusSeconds(86401)),Timestamp.from(now));
            Path directory=filesRoot.resolve("final").resolve(key.toString());Files.createDirectories(directory);Files.writeString(directory.resolve("blob"),owner);
            if(owner.equals("task")) jdbc.update("INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position) VALUES (?,?,?,'DESIGN',1)",task,file,user);
            if(owner.equals("complaint")) jdbc.update("INSERT INTO complaint_attachment VALUES (?,?,?,1)",complaint,file,user);
            if(!owner.equals("none")) retainedKeys.add(key);
        }
        jdbc.update("INSERT INTO temporary_upload(id,token,uploader_id,storage_key,state,created_at,expires_at) VALUES (?,?,?,?,'STAGING',?,?)",active,UUID.randomUUID(),user,activeStage,Timestamp.from(now.minusSeconds(86401)),Timestamp.from(now));
        Files.writeString(filesRoot.resolve("staging").resolve(activeStage+".part"),"active");
        jdbc.update("INSERT INTO temporary_upload(id,token,uploader_id,storage_key,state,created_at,expires_at) VALUES (?,?,?,?,'STAGING',?,?)",UUID.randomUUID(),UUID.randomUUID(),user,futureStage,Timestamp.from(now),Timestamp.from(now.plusSeconds(86400)));
        Files.writeString(filesRoot.resolve("staging").resolve(futureStage+".part"),"future");
        manager.commit(fixtureTransaction);
        } catch(Exception failure) { if(!fixtureTransaction.isCompleted()) manager.rollback(fixtureTransaction);throw failure; }
        var cleanup=new FileCleanupWorker(jdbc,transactions,mutations,work,uploads,files,clock);
        assertEquals(3,cleanup.runOnce().expiredUploads());assertEquals(2,count("temporary_upload"));assertEquals(2,count("file_object"));
        for(UUID key:retainedKeys) assertTrue(Files.exists(filesRoot.resolve("final").resolve(key.toString()).resolve("blob")));
        assertTrue(Files.exists(filesRoot.resolve("staging").resolve(activeStage+".part")));
        assertTrue(Files.exists(filesRoot.resolve("staging").resolve(futureStage+".part")));
        assertEquals(1,count("task_attachment"));assertEquals(1,count("complaint_attachment"));
        UUID badKey=UUID.randomUUID();Path bad=filesRoot.resolve("final").resolve(badKey.toString());Files.createDirectories(bad);
        Files.writeString(bad.resolve("unknown-evidence"),"preserve");
        jdbc.update("INSERT INTO file_cleanup_job(id,storage_key,kind,not_before) VALUES (?,?,'FINAL',?)",UUID.randomUUID(),badKey,Timestamp.from(now));
        cleanup.runOnce();assertEquals(1L,jdbc.queryForObject("SELECT attempts FROM file_cleanup_job WHERE storage_key=?",Long.class,badKey));
        assertTrue(Files.exists(bad.resolve("unknown-evidence")));
    }
    @Test @Order(5) void maintenanceMeasurementsAreSanitizedAndUnavailableSourcesStayUnknown() {
        var signals=new MaintenanceSignals(jdbc,Clock.systemUTC());var status=signals.read();
        assertEquals("CURRENT",status.fileCleanup().availability());assertEquals("CURRENT",status.eventDelivery().availability());
        assertEquals(1L,status.expiry().expiredInProgressIdempotency());assertEquals("CURRENT",status.database().availability());
        assertTrue(status.database().autovacuumEnabled());assertTrue(status.database().freezeMaxAge()>0);
        assertTrue(status.database().tablesWithoutVacuumObservation()>0);
        jdbc.execute("ALTER TABLE file_cleanup_job RENAME TO fixture_hidden_cleanup");
        try {
            var partial=signals.read();
            assertEquals("UNAVAILABLE",partial.fileCleanup().availability());
            assertNull(partial.fileCleanup().pending());
            assertEquals("CURRENT",partial.eventDelivery().availability());
            assertEquals("CURRENT",partial.database().availability());
        } finally { jdbc.execute("ALTER TABLE fixture_hidden_cleanup RENAME TO file_cleanup_job"); }
        // No FK from permanent financial/review provenance to replay envelopes or delivery rows.
        assertEquals(0L,jdbc.queryForObject("SELECT count(*) FROM pg_constraint WHERE contype='f' AND confrelid IN ('idempotency_record'::regclass,'domain_event'::regclass) AND conrelid<>'event_dispatch'::regclass",Long.class));
        var failing=mock(JdbcTemplate.class);
        when(failing.query(any(org.springframework.jdbc.core.PreparedStatementCreator.class),any(org.springframework.jdbc.core.ResultSetExtractor.class))).thenThrow(new IllegalStateException("private diagnostic"));
        var unknown=new MaintenanceSignals(failing,clock).read();
        assertEquals("UNAVAILABLE",unknown.database().availability());assertNull(unknown.expiry().uploads());assertNull(unknown.fileCleanup().pending());
        assertFalse(new tools.jackson.databind.ObjectMapper().writeValueAsString(unknown).contains("private"));
    }
}

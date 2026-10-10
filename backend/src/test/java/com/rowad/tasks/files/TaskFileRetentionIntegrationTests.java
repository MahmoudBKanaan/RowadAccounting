package com.rowad.tasks.files;

import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.operations.MaintenanceService;
import com.rowad.tasks.TaskDetailService;
import com.rowad.testing.DisposableDatabaseGuard;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/** Real PostgreSQL V47 upgrade, actual blobs, SQL clock boundaries and durable retries. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named="ROWAD_DB_URL", matches=".+")
class TaskFileRetentionIntegrationTests {
    private static final String SCHEMA="rowad_retention_"+UUID.randomUUID().toString().replace("-", "");
    private static final byte[] PDF="%PDF-1.7\nRetention fixture\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);
    private static final UUID MANAGER=UUID.randomUUID();
    private static final UUID LEGACY_TASK=UUID.randomUUID(), LEGACY_FILE=UUID.randomUUID(), LEGACY_KEY=UUID.randomUUID();
    private static Path root;
    private static String url;
    private static Instant legacyUploaded;

    @DynamicPropertySource static void fixture(DynamicPropertyRegistry registry) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        root=Files.createTempDirectory(Path.of("C:/RowadBuildCache/disposable").toRealPath(),"rowad-retention-test-");
        try(var connection=owner(); var statement=connection.createStatement()) {
            statement.execute("CREATE SCHEMA "+SCHEMA);
            statement.execute("GRANT USAGE ON SCHEMA "+SCHEMA+" TO rowad_runtime");
        }
        url=System.getenv("ROWAD_DB_URL")+"?currentSchema="+SCHEMA;
        Flyway.configure().dataSource(url,System.getenv("ROWAD_DB_MIGRATION_USER"),System.getenv("ROWAD_DB_MIGRATION_PASSWORD"))
                .schemas(SCHEMA).defaultSchema(SCHEMA).target("47").load().migrate();
        try(var connection=DriverManager.getConnection(url,System.getenv("ROWAD_DB_MIGRATION_USER"),System.getenv("ROWAD_DB_MIGRATION_PASSWORD"))) {
            var db=new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection,true));
            db.update("INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES (?,?,?,'Retention manager','test',false)",MANAGER,"retention-manager","retention-manager");
            db.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role WHERE code='SYSTEM_MANAGER'",UUID.randomUUID(),MANAGER);
            legacyUploaded=Instant.now().minus(26,ChronoUnit.DAYS).truncatedTo(ChronoUnit.MICROS);
            var finalization=legacyUploaded.plusSeconds(300);
            db.update("INSERT INTO file_object(id,storage_key,original_name,byte_size,mime_classification,sha256,uploader_id,created_at,verified_at) VALUES (?,?,'legacy.pdf',?,'application/pdf',?,?,?,?)",
                    LEGACY_FILE,LEGACY_KEY,PDF.length,sha(),MANAGER,Timestamp.from(finalization),Timestamp.from(finalization));
            db.update("INSERT INTO temporary_upload(id,token,uploader_id,storage_key,final_storage_key,state,byte_size,file_id,created_at,expires_at) VALUES (?,?,?,?,?,'CONSUMED',?,?,?,?)",
                    UUID.randomUUID(),UUID.randomUUID(),MANAGER,UUID.randomUUID(),LEGACY_KEY,PDF.length,LEGACY_FILE,Timestamp.from(legacyUploaded),Timestamp.from(legacyUploaded.plus(24,ChronoUnit.HOURS)));
            connection.setAutoCommit(false);
            db.update("INSERT INTO production_task(id,number_value,created_by,title) VALUES (?,nextval('task_number_seq'),?,'Legacy task')",LEGACY_TASK,MANAGER);
            db.update("INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position) VALUES (?,?,?,'DESIGN',1)",LEGACY_TASK,LEGACY_FILE,MANAGER);
            connection.commit(); connection.setAutoCommit(true);
            db.update("UPDATE production_task SET status='IN_PROGRESS',assigned_technician_id=?,started_at=clock_timestamp(),updated_at=clock_timestamp(),version=1 WHERE id=?",MANAGER,LEGACY_TASK);
            db.update("UPDATE production_task SET status='COMPLETED',ended_at=clock_timestamp(),updated_at=clock_timestamp(),version=2 WHERE id=?",LEGACY_TASK);
        }
        writeBlob(LEGACY_KEY);
        registry.add("spring.datasource.url",()->url); registry.add("spring.flyway.url",()->url);
        registry.add("spring.flyway.schemas",()->SCHEMA); registry.add("spring.flyway.default-schema",()->SCHEMA);
        registry.add("rowad.upload.root",()->root.toString());
        // Individual tests drive cleanup; the release fixture separately exercises scheduling.
        registry.add("rowad.files.cleanup-initial-ms",()->"3600000");
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired FileCleanupWorker cleanup;
    @Autowired FileDownloadController downloads;
    @Autowired TaskDetailService details;
    @Autowired TemporaryUploadService uploads;
    @Autowired MaintenanceService maintenance;
    @Autowired TransactionTemplate transactions;
    @Autowired Flyway flyway;

    @BeforeEach void actor() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(new SessionActor(MANAGER,0),null,List.of()));
    }
    @AfterEach void clearActor() { SecurityContextHolder.clearContext(); }
    @AfterAll static void cleanFixture() throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        try(var connection=owner(); var statement=connection.createStatement()) { statement.execute("DROP SCHEMA "+SCHEMA+" CASCADE"); }
        var parent=Path.of("C:/RowadBuildCache/disposable").toRealPath();
        if(root==null || !root.toRealPath().getParent().equals(parent) || !root.getFileName().toString().startsWith("rowad-retention-test-")) throw new IllegalStateException("Unsafe retention fixture");
        try(var paths=Files.walk(root)) { for(var path:paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
            if(!path.normalize().startsWith(root) || Files.isSymbolicLink(path)) throw new IllegalStateException("Linked retention fixture");
            Files.delete(path);
        } }
    }

    @Test void upgradesCompletedLegacyTaskWithoutRenewingItsOriginalUpload() throws Exception {
        assertEquals("48",flyway.info().current().getVersion().toString());
        assertEquals(legacyUploaded,jdbc.queryForObject("SELECT uploaded_at FROM file_object WHERE id=?",Timestamp.class,LEGACY_FILE).toInstant());
        assertEquals(legacyUploaded.plus(25,ChronoUnit.DAYS),details.get(LEGACY_TASK).attachments().getFirst().expiresAt());
        assertExpired(LEGACY_FILE);
        cleanup.runOnce();
        assertFalse(Files.exists(blob(LEGACY_KEY)));
        assertEquals("COMPLETED",details.get(LEGACY_TASK).status());
        assertTrue(details.get(LEGACY_TASK).attachments().getFirst().expired());
        assertEquals(1L,count("SELECT count(*) FROM task_attachment WHERE task_id=?",LEGACY_TASK));
        assertEquals(1L,count("SELECT count(*) FROM file_object WHERE id=? AND purged_at IS NOT NULL",LEGACY_FILE));
    }

    @Test void expiresAtBoundaryAndDeletesEvenWhenTaskIsStillCreated() throws Exception {
        var file=createExpiringTask("CREATED",false);
        assertNotNull(downloads.download(file.id()).getBody());
        awaitExpiry(file.id());
        assertExpired(file.id());
        assertTrue(Files.isRegularFile(blob(file.key()))); // Download blocking does not wait for worker.
        cleanup.runOnce(); cleanup.runOnce();
        assertFalse(Files.exists(blob(file.key())));
        assertTrue(details.get(file.task()).attachments().getFirst().expired());
    }

    @Test void removesBytesWithoutEditingClaimedOrFailedTaskHistory() throws Exception {
        for(String status:List.of("IN_PROGRESS","FAILED")) {
            var file=createExpiringTask(status,false);
            var before=jdbc.queryForMap("SELECT * FROM production_task WHERE id=?",file.task());
            awaitExpiry(file.id()); cleanup.runOnce();
            assertFalse(Files.exists(blob(file.key())));
            assertEquals(before,jdbc.queryForMap("SELECT * FROM production_task WHERE id=?",file.task()));
        }
    }

    @Test void uploadClockSurvivesDelayedFinalization() {
        var staged=uploads.stage(new MockMultipartFile("file","new.pdf","application/pdf",PDF));
        Instant uploaded=jdbc.queryForObject("SELECT created_at FROM temporary_upload WHERE id=?",Timestamp.class,staged.uploadId()).toInstant();
        var verified=uploads.finalize(staged.uploadId());
        assertEquals(uploaded,jdbc.queryForObject("SELECT uploaded_at FROM file_object WHERE id=?",Timestamp.class,verified.fileId()).toInstant());
        assertEquals(0L,count("SELECT count(*) FROM file_object WHERE id=? AND task_expires_at IS NOT NULL",verified.fileId()));
    }

    @Test void immutableLifetimeCannotBeExtendedByRuntimeSqlOrRebinding() throws Exception {
        var file=createExpiringTask("CREATED",false);
        assertThrows(DataAccessException.class,()->jdbc.update("UPDATE file_object SET task_expires_at=task_expires_at+interval '1 hour' WHERE id=?",file.id()));
        assertThrows(DataAccessException.class,()->jdbc.update("UPDATE file_object SET purged_at=clock_timestamp() WHERE id=?",file.id()));
        awaitExpiry(file.id());
        assertThrows(DataAccessException.class,()->transactions.executeWithoutResult(s->{
            jdbc.update("DELETE FROM task_attachment WHERE task_id=?",file.task());
            jdbc.update("INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position) VALUES (?,?,?,'DESIGN',1)",file.task(),file.id(),MANAGER);
        }));
        assertEquals(1L,count("SELECT count(*) FROM task_attachment WHERE task_id=?",file.task()));
        cleanup.runOnce();
    }

    @Test void storageFailureKeepsDurableRetryAndDoesNotPretendDeletionSucceeded() throws Exception {
        var file=createExpiringTask("CREATED",false);
        var unexpected=blob(file.key()).getParent().resolve("unexpected-entry"); Files.writeString(unexpected,"guard");
        awaitExpiry(file.id()); cleanup.runOnce();
        assertExpired(file.id()); assertTrue(Files.isRegularFile(blob(file.key())));
        assertEquals(0L,count("SELECT count(*) FROM file_object WHERE id=? AND purged_at IS NOT NULL",file.id()));
        assertEquals(1L,count("SELECT count(*) FROM file_cleanup_job WHERE storage_key=? AND attempts=1 AND last_error='FILESYSTEM'",file.key()));
        Files.delete(unexpected);
        jdbc.update("UPDATE file_cleanup_job SET not_before=clock_timestamp()-interval '1 second' WHERE storage_key=?",file.key());
        cleanup.runOnce(); assertFalse(Files.exists(blob(file.key())));
    }

    @Test void sharedComplaintReferenceKeepsItsBytesButTaskAccessStillExpires() throws Exception {
        var file=createExpiringTask("CREATED",true);
        awaitExpiry(file.id()); cleanup.runOnce();
        assertExpired(file.id()); assertTrue(Files.isRegularFile(blob(file.key())));
        assertEquals(0L,count("SELECT count(*) FROM file_object WHERE id=? AND purged_at IS NOT NULL",file.id()));
    }

    @Test void maintenanceHoldsExpiryDeletionThenReleaseResumesIt() throws Exception {
        var file=createExpiringTask("CREATED",false);
        awaitExpiry(file.id());
        UUID token=maintenance.prepare("retention-test");
        try { cleanup.runOnce(); assertTrue(Files.isRegularFile(blob(file.key()))); assertExpired(file.id()); }
        finally { maintenance.release(token, true); } // This fixture has no backup reader.
        cleanup.runOnce(); assertFalse(Files.exists(blob(file.key())));
    }

    private record Fixture(UUID task,UUID id,UUID key) {}
    private Fixture createExpiringTask(String status,boolean complaint) throws Exception {
        UUID task=UUID.randomUUID(),id=UUID.randomUUID(),key=UUID.randomUUID(); writeBlob(key);
        var expires=Instant.now().plusSeconds(2).truncatedTo(ChronoUnit.MICROS);
        jdbc.update("INSERT INTO file_object(id,storage_key,original_name,byte_size,mime_classification,sha256,uploader_id,verified_at,uploaded_at) VALUES (?,?,'design.pdf',?,'application/pdf',?, ?,clock_timestamp(),?)",
                id,key,PDF.length,sha(),MANAGER,Timestamp.from(expires.minus(25,ChronoUnit.DAYS)));
        transactions.executeWithoutResult(s->{
            jdbc.update("INSERT INTO production_task(id,number_value,created_by,title) VALUES (?,nextval('task_number_seq'),?,'Retention task')",task,MANAGER);
            jdbc.update("INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position) VALUES (?,?,?,'DESIGN',1)",task,id,MANAGER);
        });
        if(!status.equals("CREATED")) jdbc.update("UPDATE production_task SET status='IN_PROGRESS',assigned_technician_id=?,started_at=clock_timestamp(),updated_at=clock_timestamp(),version=1 WHERE id=?",MANAGER,task);
        if(status.equals("FAILED")) jdbc.update("UPDATE production_task SET status='FAILED',ended_at=clock_timestamp(),failure_reason='Fixture outcome',updated_at=clock_timestamp(),version=2 WHERE id=?",task);
        if(complaint) {
            var complaintId=UUID.randomUUID();
            jdbc.update("INSERT INTO complaint(id,submitted_by,anonymous,type_code,title,body) VALUES (?,?,false,'OTHER','Retention complaint','Complaint evidence')",complaintId,MANAGER);
            jdbc.update("INSERT INTO complaint_attachment(complaint_id,file_id,submitted_by,position) VALUES (?,?,?,1)",complaintId,id,MANAGER);
        }
        return new Fixture(task,id,key);
    }
    private void awaitExpiry(UUID id) throws Exception {
        long limit=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while(Boolean.TRUE.equals(jdbc.queryForObject("SELECT task_expires_at>clock_timestamp() FROM file_object WHERE id=?",Boolean.class,id))) {
            if(System.nanoTime()>limit) fail("Expiry fixture deadline exceeded"); Thread.sleep(20);
        }
    }
    private void assertExpired(UUID id) {
        assertEquals(404,assertThrows(BusinessRuleException.class,()->downloads.download(id)).status().value());
        assertThrows(BusinessRuleException.class,()->downloads.thumbnail(id));
    }
    private long count(String sql,UUID id) { return jdbc.queryForObject(sql,Long.class,id); }
    private static String sha() throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(PDF)); }
    private static Path blob(UUID key) { return root.resolve("final").resolve(key.toString()).resolve("blob"); }
    private static void writeBlob(UUID key) throws Exception { Files.createDirectories(blob(key).getParent()); Files.write(blob(key),PDF); }
    private static Connection owner() throws Exception { return DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),System.getenv("ROWAD_DB_MIGRATION_USER"),System.getenv("ROWAD_DB_MIGRATION_PASSWORD")); }
}

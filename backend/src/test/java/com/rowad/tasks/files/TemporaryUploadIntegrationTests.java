package com.rowad.tasks.files;

import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.operations.MaintenancePhase;
import com.rowad.operations.MaintenanceService;
import com.rowad.testing.DisposableDatabaseGuard;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.FilterInputStream;
import java.io.SequenceInputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.mock.web.MockMultipartFile;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class TemporaryUploadIntegrationTests {
    private static final String SCHEMA = "rowad_upload_fixture_"
            + UUID.randomUUID().toString().replace("-", "");
    private static Path root;

    @DynamicPropertySource
    static void isolatedDisposableSchema(DynamicPropertyRegistry registry) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        Path parent = Path.of("C:/RowadBuildCache/disposable").toRealPath();
        root = Files.createTempDirectory(parent, "rowad-upload-test-");
        String base = System.getenv("ROWAD_DB_URL");
        try (Connection admin = DriverManager.getConnection(base,
                System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
                Statement sql = admin.createStatement()) {
            sql.execute("CREATE SCHEMA " + SCHEMA);
            sql.execute("GRANT USAGE ON SCHEMA " + SCHEMA + " TO rowad_runtime");
        }
        String isolated = base + "?currentSchema=" + SCHEMA;
        registry.add("spring.datasource.url", () -> isolated);
        registry.add("spring.flyway.url", () -> isolated);
        registry.add("spring.flyway.schemas", () -> SCHEMA);
        registry.add("spring.flyway.default-schema", () -> SCHEMA);
        registry.add("rowad.upload.root", () -> root.toString());
    }

    @Autowired private TemporaryUploadService uploads;
    @Autowired private UploadController controller;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MaintenanceService maintenance;
    private UUID owner;
    private UUID other;

    @BeforeEach void users() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        owner = user("EMPLOYEE");
        other = user("EMPLOYEE");
        actor(owner);
    }

    @AfterEach void clearActor() { SecurityContextHolder.clearContext(); }

    @Test void maintenanceDrainsAnActualUploadStreamBeforeSnapshotReady() throws Exception {
        CountDownLatch copying = new CountDownLatch(1);
        CountDownLatch releaseCopy = new CountDownLatch(1);
        byte[] bytes = "%PDF-1.7\nvalid\n%%EOF".getBytes(StandardCharsets.US_ASCII);
        MultipartFile slow = new MockMultipartFile("file", "design.pdf", "application/pdf", bytes) {
            @Override public InputStream getInputStream() {
                return new FilterInputStream(new ByteArrayInputStream(bytes)) {
                    private boolean paused;
                    @Override public int read(byte[] target, int offset, int length) throws IOException {
                        if (!paused) {
                            paused = true;
                            copying.countDown();
                            try {
                                if (!releaseCopy.await(30, TimeUnit.SECONDS))
                                    throw new IOException("test upload pause timed out");
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new IOException(interrupted);
                            }
                        }
                        return super.read(target, offset, length);
                    }
                };
            }
        };
        UUID token = null;
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var upload = workers.submit(() -> {
                actor(owner);
                try { return assertThrows(BusinessRuleException.class, () -> uploads.stage(slow)); }
                finally { SecurityContextHolder.clearContext(); }
            });
            try {
                assertTrue(copying.await(30, TimeUnit.SECONDS),
                        "Upload did not reach its input stream before maintenance began");
                token = maintenance.prepare("upload-race-test");
                UUID activeToken = token;
                var quiesce = workers.submit(() -> maintenance.quiesce(activeToken));
                assertFalse(quiesce.isDone());
                releaseCopy.countDown();
                assertEquals("LOCAL_MAINTENANCE", upload.get(30, TimeUnit.SECONDS).code());
                assertEquals(MaintenancePhase.QUIESCED,
                        quiesce.get(30, TimeUnit.SECONDS).phase());
                assertEquals("LOCAL_MAINTENANCE", assertThrows(BusinessRuleException.class,
                        () -> uploads.stage(new MockMultipartFile("file", "new.pdf",
                                "application/pdf", bytes))).code());
                try (var staged = Files.list(root.resolve("staging"))) {
                    assertEquals(0, staged.count());
                }
            } finally {
                releaseCopy.countDown();
                if (token != null) maintenance.release(token, true);
            }
        }
    }

    @AfterAll static void removeDisposableStaging() throws Exception {
        if (root == null) return;
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        try (Connection admin = DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),
                System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
                Statement sql = admin.createStatement()) {
            sql.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        }
        Path parent = Path.of("C:/RowadBuildCache/disposable").toRealPath();
        if (!root.toRealPath().getParent().equals(parent)
                || !root.getFileName().toString().startsWith("rowad-upload-test-")) {
            throw new IllegalStateException("Unsafe test staging cleanup path");
        }
        Path staging = root.resolve("staging");
        if (Files.exists(staging)) {
            try (var files = Files.list(staging)) {
                for (Path file : files.toList()) {
                    if (!Files.isRegularFile(file) || !file.getFileName().toString()
                            .matches("[0-9a-f-]{36}\\.part")) {
                        throw new IllegalStateException("Unexpected test staging file");
                    }
                    Files.delete(file);
                }
            }
            Files.delete(staging);
        }
        Path finalDirectory = root.resolve("final");
        if (Files.exists(finalDirectory)) {
            try (var files = Files.list(finalDirectory)) {
                if (files.findAny().isPresent())
                    throw new IllegalStateException("Unexpected finalized test file");
            }
            Files.delete(finalDirectory);
        }
        Files.delete(root);
    }

    @Test void streamsExactLimitWithoutHeapBufferAndKeepsOwnerScope() throws Exception {
        var staged = uploads.stage(new StreamingFile(100_000_000L, 1));
        assertEquals("STAGED", staged.status());
        assertEquals(100_000_000L, staged.byteSize());
        UUID key = jdbc.queryForObject("SELECT storage_key FROM temporary_upload WHERE id=?",
                UUID.class, staged.uploadId());
        Path file = root.resolve("staging").resolve(key + ".part");
        assertEquals(100_000_000L, Files.size(file));
        assertEquals("design.pdf", jdbc.queryForObject("SELECT original_name "
                + "FROM temporary_upload WHERE id=?", String.class, staged.uploadId()));
        assertEquals("application/pdf", jdbc.queryForObject("SELECT mime_classification "
                + "FROM temporary_upload WHERE id=?", String.class, staged.uploadId()));
        String sha = jdbc.queryForObject("SELECT sha256 FROM temporary_upload WHERE id=?",
                String.class, staged.uploadId());
        assertNotNull(sha);
        assertTrue(sha.matches("[0-9a-f]{64}"));
        assertEquals(owner, jdbc.queryForObject("SELECT uploader_id FROM temporary_upload "
                + "WHERE id=?", UUID.class, staged.uploadId()));
        assertEquals(24 * 3600L, jdbc.queryForObject("SELECT EXTRACT(EPOCH FROM "
                + "(expires_at-created_at)) FROM temporary_upload WHERE id=?",
                java.math.BigDecimal.class, staged.uploadId()).longValue());
        actor(other);
        assertEquals("UPLOAD_NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> uploads.cancel(staged.uploadId())).code());
        assertTrue(Files.exists(file));
        actor(owner);
        uploads.cancel(staged.uploadId());
        assertFalse(Files.exists(file));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM temporary_upload "
                + "WHERE id=?", Long.class, staged.uploadId()));
    }

    @Test void uploaderCapacityWarningIsScopedToTaskCreators() {
        assertNotNull(controller.capacity().level());
        UUID technician = user("TECHNICIAN");
        actor(technician);
        assertThrows(AccessDeniedException.class, controller::capacity);
    }

    @Test void twoConcurrentMaximumStreamsRecordHeapAndDirectBufferUse() throws Exception {
        long heapBefore = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
        long directBefore = directBufferBytes();
        long heapPeak = heapBefore;
        long directPeak = directBefore;
        CountDownLatch start = new CountDownLatch(1);
        TemporaryUploadService.StagedUpload firstUpload;
        TemporaryUploadService.StagedUpload secondUpload;
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = workers.submit(() -> measuredUpload(start));
            var second = workers.submit(() -> measuredUpload(start));
            start.countDown();
            while (!first.isDone() || !second.isDone()) {
                heapPeak = Math.max(heapPeak,
                        ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
                directPeak = Math.max(directPeak, directBufferBytes());
                Thread.sleep(10);
            }
            firstUpload = first.get(90, TimeUnit.SECONDS);
            secondUpload = second.get(90, TimeUnit.SECONDS);
            assertEquals(100_000_000L, firstUpload.byteSize());
            assertEquals(100_000_000L, secondUpload.byteSize());
        }
        System.out.println("UPLOAD_MEMORY two_100MB_streams heapBefore=" + heapBefore
                + " heapPeak=" + heapPeak + " directBefore=" + directBefore
                + " directPeak=" + directPeak
                + " (direct buffer pool excludes other native allocations)");
        uploads.cancel(firstUpload.uploadId());
        uploads.cancel(secondUpload.uploadId());
    }

    private TemporaryUploadService.StagedUpload measuredUpload(CountDownLatch start) {
        actor(owner);
        try {
            if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Upload start timeout");
            long pauseMs = Long.getLong("rowad.upload.nmt.pause-ms", 0L);
            MultipartFile file = pauseMs <= 0 ? new StreamingFile(100_000_000L, 1)
                    : pausingFile(pauseMs);
            return uploads.stage(file);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        } finally { SecurityContextHolder.clearContext(); }
    }

    private static MultipartFile pausingFile(long pauseMs) {
        return new StreamingFile(100_000_000L, 1) {
            @Override public InputStream getInputStream() {
                return new FilterInputStream(super.getInputStream()) {
                    private long copied;
                    private boolean paused;
                    @Override public int read(byte[] bytes, int offset, int length)
                            throws IOException {
                        int count = super.read(bytes, offset, length);
                        if (count > 0) copied += count;
                        if (!paused && copied >= 50_000_000L) {
                            paused = true;
                            try { Thread.sleep(pauseMs); }
                            catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                                throw new IOException("Interrupted NMT sample pause", ex);
                            }
                        }
                        return count;
                    }
                };
            }
        };
    }

    private static long directBufferBytes() {
        return ManagementFactory.getPlatformMXBeans(java.lang.management.BufferPoolMXBean.class)
                .stream().filter(pool -> pool.getName().equals("direct"))
                .mapToLong(java.lang.management.BufferPoolMXBean::getMemoryUsed).sum();
    }

    @Test void extraActualByteFailsEvenWhenClientClaimsSmallSize() throws Exception {
        BusinessRuleException oversized = assertThrows(BusinessRuleException.class,
                () -> uploads.stage(new StreamingFile(100_000_001L, 1)));
        assertEquals("FILE_TOO_LARGE", oversized.code());
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM temporary_upload "
                + "WHERE uploader_id=? AND state='FAILED'", Long.class, owner));
        try (var files = Files.list(root.resolve("staging"))) {
            assertEquals(0, files.count());
        }
    }

    @Test void hostileNamesAndActivePayloadsNeverReachStagedState() throws Exception {
        byte[] pdf = "%PDF-1.7\n/JavaScript (run)\n%%EOF".getBytes(StandardCharsets.US_ASCII);
        for (String name : List.of("../design.pdf", "C:\\design.pdf", "script.exe")) {
            assertThrows(BusinessRuleException.class, () -> uploads.stage(
                    new MockMultipartFile("file", name, "application/pdf", pdf)));
        }
        assertEquals("UNSUPPORTED_DESIGN_FILE", assertThrows(BusinessRuleException.class,
                () -> uploads.stage(new MockMultipartFile("file", "active.pdf",
                        "application/pdf", pdf))).code());
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM temporary_upload "
                + "WHERE uploader_id=? AND state='STAGED'", Long.class, owner));
        try (var files = Files.list(root.resolve("staging"))) {
            assertEquals(0, files.count());
        }
    }

    @Test void interruptedAndDiskFullStyleIoLeaveOnlyFailedTemporaryRows() throws Exception {
        var valid = uploads.stage(new MockMultipartFile("file", "prior.pdf",
                "application/pdf", "%PDF-1.7\nvalid\n%%EOF".getBytes(StandardCharsets.US_ASCII)));
        UUID validKey = jdbc.queryForObject("SELECT storage_key FROM temporary_upload WHERE id=?",
                UUID.class, valid.uploadId());
        Path validPath = root.resolve("staging").resolve(validKey + ".part");
        byte[] prior = Files.readAllBytes(validPath);
        for (String cause : List.of("network interrupted", "No space left on device")) {
            assertEquals("UPLOAD_STORAGE_UNAVAILABLE", assertThrows(BusinessRuleException.class,
                    () -> uploads.stage(interruptedFile(cause))).code());
            assertEquals("STAGED", jdbc.queryForObject("SELECT state FROM temporary_upload "
                    + "WHERE id=?", String.class, valid.uploadId()));
            assertArrayEquals(prior, Files.readAllBytes(validPath));
        }
        assertEquals(2L, jdbc.queryForObject("SELECT count(*) FROM temporary_upload "
                + "WHERE uploader_id=? AND state='FAILED'", Long.class, owner));
        try (var files = Files.list(root.resolve("staging"))) {
            assertEquals(1, files.count());
        }
        uploads.cancel(valid.uploadId());
    }

    private static MultipartFile interruptedFile(String cause) {
        byte[] bytes = new byte[20_000];
        System.arraycopy("%PDF-1.7\n".getBytes(StandardCharsets.US_ASCII), 0,
                bytes, 0, 9);
        return new MockMultipartFile("file", "broken.pdf", "application/pdf", bytes) {
            @Override public InputStream getInputStream() {
                return new InputStream() {
                    private int offset;
                    @Override public int read() throws IOException {
                        if (offset >= 10_000) throw new IOException(cause);
                        return bytes[offset++];
                    }
                    @Override public int read(byte[] target, int start, int length)
                            throws IOException {
                        if (offset >= 10_000) throw new IOException(cause);
                        int copied = Math.min(length, 10_000 - offset);
                        System.arraycopy(bytes, offset, target, start, copied);
                        offset += copied;
                        return copied;
                    }
                };
            }
        };
    }

    private UUID user(String role) {
        UUID id = UUID.randomUUID();
        String name = "upload" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'رافع اختبار','test',false)",
                id, name, name);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code=?", UUID.randomUUID(), id, role);
        return id;
    }

    private void actor(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }

    private static class StreamingFile implements MultipartFile {
        private static final byte[] HEADER = "%PDF-1.7\n".getBytes(StandardCharsets.US_ASCII);
        private final long realSize;
        private final long claimedSize;
        StreamingFile(long realSize, long claimedSize) {
            this.realSize = realSize;
            this.claimedSize = claimedSize;
        }
        @Override public String getName() { return "file"; }
        @Override public String getOriginalFilename() { return "design.pdf"; }
        @Override public String getContentType() { return "application/pdf"; }
        @Override public boolean isEmpty() { return false; }
        @Override public long getSize() { return claimedSize; }
        @Override public byte[] getBytes() { throw new AssertionError("Whole-file heap read"); }
        @Override public InputStream getInputStream() {
            return new SequenceInputStream(new ByteArrayInputStream(HEADER),
                    new RepeatingInput(realSize - HEADER.length));
        }
        @Override public void transferTo(java.io.File destination) {
            throw new AssertionError("Unbounded transfer");
        }
    }

    private static final class RepeatingInput extends InputStream {
        private long remaining;
        RepeatingInput(long remaining) { this.remaining = remaining; }
        @Override public int read() { return remaining-- > 0 ? 'x' : -1; }
        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            if (remaining <= 0) return -1;
            int count = (int) Math.min(remaining, length);
            java.util.Arrays.fill(buffer, offset, offset + count, (byte) 'x');
            remaining -= count;
            return count;
        }
    }
}

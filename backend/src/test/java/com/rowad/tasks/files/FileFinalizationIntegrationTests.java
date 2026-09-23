package com.rowad.tasks.files;

import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.testing.DisposableDatabaseGuard;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class FileFinalizationIntegrationTests {
    private static final String SCHEMA = "rowad_final_file_"
            + UUID.randomUUID().toString().replace("-", "");
    private static Path root;
    private static final byte[] PDF = "%PDF-1.7\nVerified design bytes\n%%EOF\n"
            .getBytes(StandardCharsets.US_ASCII);

    @DynamicPropertySource
    static void isolatedDisposableSchema(DynamicPropertyRegistry registry) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        Path parent = Path.of("C:/RowadBuildCache/disposable").toRealPath();
        root = Files.createTempDirectory(parent, "rowad-final-file-test-");
        try (Connection admin = migrationConnection(); Statement sql = admin.createStatement()) {
            sql.execute("CREATE SCHEMA " + SCHEMA);
            sql.execute("GRANT USAGE ON SCHEMA " + SCHEMA + " TO rowad_runtime");
        }
        String isolated = System.getenv("ROWAD_DB_URL") + "?currentSchema=" + SCHEMA;
        registry.add("spring.datasource.url", () -> isolated);
        registry.add("spring.flyway.url", () -> isolated);
        registry.add("spring.flyway.schemas", () -> SCHEMA);
        registry.add("spring.flyway.default-schema", () -> SCHEMA);
        registry.add("rowad.upload.root", () -> root.toString());
    }

    @Autowired private TemporaryUploadService uploads;
    @Autowired private FileStore files;
    @Autowired private JdbcTemplate jdbc;
    private UUID owner;

    @BeforeEach void owner() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        owner = UUID.randomUUID();
        String username = "final" + owner.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'رافع اختبار','test',false)",
                owner, username, username);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='EMPLOYEE'", UUID.randomUUID(), owner);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(owner, 0), null, List.of()));
    }

    @AfterEach void clearActor() { SecurityContextHolder.clearContext(); }

    @AfterAll static void removeDisposableFiles() throws Exception {
        if (root == null) return;
        Path parent = Path.of("C:/RowadBuildCache/disposable").toRealPath();
        if (!root.toRealPath().getParent().equals(parent)
                || !root.getFileName().toString().startsWith("rowad-final-file-test-")) {
            throw new IllegalStateException("Unsafe finalization-test cleanup path");
        }
        Path staging = root.resolve("staging");
        try (var entries = Files.list(staging)) {
            for (Path path : entries.toList()) {
                if (!Files.isRegularFile(path) || !path.getFileName().toString()
                        .matches("[0-9a-f-]{36}\\.part")) throw new IllegalStateException("Unexpected staging file");
                Files.delete(path);
            }
        }
        Files.delete(staging);
        Path finals = root.resolve("final");
        try (var entries = Files.list(finals)) {
            for (Path directory : entries.toList()) {
                if (!Files.isDirectory(directory) || !directory.getFileName().toString()
                        .matches("[0-9a-f-]{36}")) throw new IllegalStateException("Unexpected final directory");
                try (var children = Files.list(directory)) {
                    for (Path blob : children.toList()) {
                        if (!blob.getFileName().toString().equals("blob")
                                || !Files.isRegularFile(blob)) throw new IllegalStateException("Unexpected final file");
                        Files.delete(blob);
                    }
                }
                Files.delete(directory);
            }
        }
        Files.delete(finals);
        Files.delete(root);
    }

    @Test void finalReferenceHasExactOriginalChecksumAndIsIdempotent() throws Exception {
        UUID uploadId = staged();
        UUID finalKey = finalKey(uploadId);
        UUID stageKey = stageKey(uploadId);
        var verified = uploads.finalize(uploadId);
        assertEquals("VERIFIED", verified.status());
        assertEquals("application/pdf", verified.mimeClassification());
        assertEquals(PDF.length, verified.byteSize());
        assertEquals(sha256(PDF), verified.sha256());
        assertArrayEquals(PDF, Files.readAllBytes(files.finalPath(finalKey)));
        assertFalse(Files.exists(files.stagingPath(stageKey)));
        assertEquals(verified.fileId(), jdbc.queryForObject(
                "SELECT file_id FROM temporary_upload WHERE id=?", UUID.class, uploadId));
        assertEquals(finalKey, jdbc.queryForObject(
                "SELECT storage_key FROM file_object WHERE id=?", UUID.class, verified.fileId()));
        assertEquals(verified, uploads.finalize(uploadId));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM file_object "
                + "WHERE storage_key=?", Long.class, finalKey));
        assertEquals("UPLOAD_NOT_CANCELLABLE", assertThrows(BusinessRuleException.class,
                () -> uploads.cancel(uploadId)).code());
        assertArrayEquals(PDF, Files.readAllBytes(files.finalPath(finalKey)));
    }

    @Test void changedStageCannotBecomeAValidReference() throws Exception {
        UUID uploadId = staged();
        byte[] altered = PDF.clone();
        altered[12] ^= 1;
        Files.write(files.stagingPath(stageKey(uploadId)), altered);
        assertEquals("UPLOAD_CHANGED", assertThrows(BusinessRuleException.class,
                () -> uploads.finalize(uploadId)).code());
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM file_object "
                + "WHERE storage_key=?", Long.class, finalKey(uploadId)));
        assertFalse(Files.exists(files.finalPath(finalKey(uploadId))));
        assertEquals("STAGED", jdbc.queryForObject("SELECT state FROM temporary_upload "
                + "WHERE id=?", String.class, uploadId));
    }

    @Test void failedReferenceCommitLeavesRecoverableOrphanNotSuccessfulAttachment() throws Exception {
        UUID uploadId = staged();
        UUID finalKey = finalKey(uploadId);
        try (Connection admin = migrationConnection(SCHEMA); Statement sql = admin.createStatement()) {
            sql.execute("CREATE FUNCTION fail_file_insert() RETURNS trigger LANGUAGE plpgsql "
                    + "AS $$ BEGIN RAISE EXCEPTION 'disposable forced insert failure'; END $$");
            sql.execute("CREATE TRIGGER force_file_insert_failure BEFORE INSERT ON file_object "
                    + "FOR EACH ROW EXECUTE FUNCTION fail_file_insert()");
        }
        try {
            assertThrows(RuntimeException.class, () -> uploads.finalize(uploadId));
        } finally {
            try (Connection admin = migrationConnection(SCHEMA);
                    Statement sql = admin.createStatement()) {
                sql.execute("DROP TRIGGER force_file_insert_failure ON file_object");
                sql.execute("DROP FUNCTION fail_file_insert()");
            }
        }
        assertFalse(Files.exists(files.stagingPath(stageKey(uploadId))));
        assertArrayEquals(PDF, Files.readAllBytes(files.finalPath(finalKey)));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM file_object "
                + "WHERE storage_key=?", Long.class, finalKey));
        assertEquals("STAGED", jdbc.queryForObject("SELECT state FROM temporary_upload "
                + "WHERE id=?", String.class, uploadId));
        assertNull(jdbc.queryForObject("SELECT file_id FROM temporary_upload WHERE id=?",
                UUID.class, uploadId));
        var recovered = uploads.finalize(uploadId);
        assertEquals("VERIFIED", recovered.status());
        assertEquals(sha256(PDF), recovered.sha256());
    }

    @Test void existingFinalBlobIsNeverOverwritten() throws Exception {
        UUID uploadId = staged();
        Path target = files.finalPath(finalKey(uploadId));
        Files.createDirectory(target.getParent());
        byte[] original = "reserved-other-blob".getBytes(StandardCharsets.US_ASCII);
        Files.write(target, original);
        assertEquals("UPLOAD_CHANGED", assertThrows(BusinessRuleException.class,
                () -> uploads.finalize(uploadId)).code());
        assertArrayEquals(original, Files.readAllBytes(target));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM file_object "
                + "WHERE storage_key=?", Long.class, finalKey(uploadId)));
    }

    @Test void unfinishedAndOtherUsersUploadsCannotBeFinalized() {
        UUID uploadId = staged();
        UUID other = UUID.randomUUID();
        String username = "other" + other.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'موظف آخر','test',false)",
                other, username, username);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='EMPLOYEE'", UUID.randomUUID(), other);
        actor(other);
        assertEquals("UPLOAD_NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> uploads.finalize(uploadId)).code());
        actor(owner);
        jdbc.update("UPDATE temporary_upload SET state='STAGING' WHERE id=?", uploadId);
        assertEquals("UPLOAD_NOT_STAGED", assertThrows(BusinessRuleException.class,
                () -> uploads.finalize(uploadId)).code());
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM file_object "
                + "WHERE storage_key=?", Long.class, finalKey(uploadId)));
    }

    private UUID staged() {
        return uploads.stage(new MockMultipartFile("file", "artwork.pdf", "application/pdf", PDF))
                .uploadId();
    }
    private UUID finalKey(UUID uploadId) {
        return jdbc.queryForObject("SELECT final_storage_key FROM temporary_upload WHERE id=?",
                UUID.class, uploadId);
    }
    private UUID stageKey(UUID uploadId) {
        return jdbc.queryForObject("SELECT storage_key FROM temporary_upload WHERE id=?",
                UUID.class, uploadId);
    }
    private static String sha256(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }
    private void actor(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }
    private static Connection migrationConnection() throws Exception {
        return DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),
                System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
    }
    private static Connection migrationConnection(String schema) throws Exception {
        return DriverManager.getConnection(System.getenv("ROWAD_DB_URL")
                        + "?currentSchema=" + schema,
                System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
    }
}

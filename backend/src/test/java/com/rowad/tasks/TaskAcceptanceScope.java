package com.rowad.tasks;

import com.rowad.identity.SessionActor;
import com.rowad.tasks.files.TemporaryUploadService;
import com.rowad.testing.DisposableDatabaseGuard;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;

/** Isolated PostgreSQL/file scope shared by the task acceptance test classes only. */
final class TaskAcceptanceScope implements AutoCloseable {
    private static final Path PARENT = Path.of("C:/RowadBuildCache/disposable");
    private static final byte[] PDF = "%PDF-1.7\nTask acceptance design\n%%EOF\n"
            .getBytes(StandardCharsets.US_ASCII);
    private final String schema;
    private final Path root;

    private TaskAcceptanceScope(String schema, Path root) {
        this.schema = schema;
        this.root = root;
    }

    static TaskAcceptanceScope open(String prefix) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        if (!prefix.matches("rowad_[a-z_]+_")) {
            throw new IllegalStateException("Unsafe task acceptance fixture root/prefix");
        }
        String schema = prefix + UUID.randomUUID().toString().replace("-", "");
        Path root = Files.createTempDirectory(PARENT, "rowad-task-acceptance-");
        try (Connection admin = migrationConnection(); Statement sql = admin.createStatement()) {
            sql.execute("CREATE SCHEMA " + schema);
            sql.execute("GRANT USAGE ON SCHEMA " + schema + " TO rowad_runtime");
        }
        return new TaskAcceptanceScope(schema, root);
    }

    void bind(DynamicPropertyRegistry registry) {
        String isolated = System.getenv("ROWAD_DB_URL") + "?currentSchema=" + schema;
        registry.add("spring.datasource.url", () -> isolated);
        registry.add("spring.flyway.url", () -> isolated);
        registry.add("spring.flyway.schemas", () -> schema);
        registry.add("spring.flyway.default-schema", () -> schema);
        registry.add("rowad.upload.root", () -> root.toString());
    }

    UUID user(JdbcTemplate jdbc, String role, String label) {
        UUID id = UUID.randomUUID();
        String username = "task" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,?, 'test',false)",
                id, username, username, label);
        addRole(jdbc, id, role);
        return id;
    }

    void addRole(JdbcTemplate jdbc, UUID user, String role) {
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code=?", UUID.randomUUID(), user, role);
    }

    UUID upload(TemporaryUploadService uploads, UUID owner, String name) {
        actor(owner, 0);
        UUID id = uploads.stage(new MockMultipartFile("file", name,
                "application/pdf", PDF)).uploadId();
        uploads.finalize(id);
        return id;
    }

    static void actor(UUID id, long authVersion) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, authVersion), null, List.of()));
    }

    static void clearActor() { SecurityContextHolder.clearContext(); }

    static String key() { return UUID.randomUUID().toString(); }

    @Override public void close() throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        if (!schema.matches("rowad_[a-z_]+_[0-9a-f]{32}")) {
            throw new IllegalStateException("Unsafe task acceptance schema");
        }
        try (Connection admin = migrationConnection(); Statement sql = admin.createStatement()) {
            sql.execute("DROP SCHEMA " + schema + " CASCADE");
        }
        Path safeParent = PARENT.toRealPath();
        if (!root.toRealPath().getParent().equals(safeParent)
                || !root.getFileName().toString().startsWith("rowad-task-acceptance-")) {
            throw new IllegalStateException("Unsafe task acceptance cleanup path");
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                if (!path.normalize().startsWith(root) || Files.isSymbolicLink(path)) {
                    throw new IllegalStateException("Unexpected task acceptance file");
                }
                Files.delete(path);
            }
        }
    }

    private static Connection migrationConnection() throws Exception {
        return DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),
                System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
    }
}

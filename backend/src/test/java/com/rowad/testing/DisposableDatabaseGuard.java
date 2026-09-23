package com.rowad.testing;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Locale;

/** Fails before Spring creates a DataSource/Flyway against an unsafe target. */
public final class DisposableDatabaseGuard {
    private static final String DATABASE_URL =
            "jdbc:postgresql://127.0.0.1:55435/rowad_test_0205";
    private static final Path ALLOWED_ROOT =
            Path.of("C:/RowadBuildCache/disposable").toAbsolutePath().normalize();
    private static final String MARKER = "ROWAD_DISPOSABLE_TEST_CLUSTER_0205";

    private DisposableDatabaseGuard() {}

    public static void assertInputSafe(String url, Path clusterDirectory) {
        if (!DATABASE_URL.equals(url)) {
            throw new IllegalStateException("Integration test URL must be the fixed disposable loopback database");
        }
        if (clusterDirectory == null || !clusterDirectory.isAbsolute()) {
            throw new IllegalStateException("Disposable cluster directory must be absolute");
        }
        Path normalized = clusterDirectory.toAbsolutePath().normalize();
        if (!normalized.startsWith(ALLOWED_ROOT) || normalized.equals(ALLOWED_ROOT)
                || normalized.toString().toLowerCase(Locale.ROOT).contains("onedrive")
                || normalized.toString().toLowerCase(Locale.ROOT).contains("rowaddata")
                || normalized.toString().toLowerCase(Locale.ROOT).contains("rowad_pgdata")) {
            throw new IllegalStateException("Integration test cluster is outside the disposable cache");
        }
    }

    public static void verifyEnvironmentAndServer() {
        String url = System.getenv("ROWAD_DB_URL");
        String directory = System.getenv("ROWAD_TEST_CLUSTER_DIR");
        if (directory == null || directory.isBlank()) {
            throw new IllegalStateException("ROWAD_TEST_CLUSTER_DIR is required for database tests");
        }
        Path clusterDirectory = Path.of(directory);
        assertInputSafe(url, clusterDirectory);
        try {
            Path realCluster = clusterDirectory.toRealPath();
            if (!realCluster.startsWith(ALLOWED_ROOT)
                    || !MARKER.equals(Files.readString(realCluster.resolve("ROWAD_TEST_ONLY.marker")).trim())) {
                throw new IllegalStateException("Disposable cluster marker is missing or invalid");
            }
            String user = System.getenv("ROWAD_DB_MIGRATION_USER");
            String password = System.getenv("ROWAD_DB_MIGRATION_PASSWORD");
            if (!"rowad_migrator".equals(user)) {
                throw new IllegalStateException("Unexpected migration role for test database");
            }
            try (Connection connection = DriverManager.getConnection(url, user, password);
                 Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("SELECT current_setting('data_directory')")) {
                if (!result.next() || !Path.of(result.getString(1)).toRealPath().equals(realCluster)) {
                    throw new IllegalStateException("Server data directory does not match disposable marker");
                }
            }
        } catch (Exception exception) {
            throw new IllegalStateException("Refusing a non-disposable PostgreSQL integration target", exception);
        }
    }
}

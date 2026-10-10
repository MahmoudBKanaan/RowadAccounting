package com.rowad.testing;

import com.rowad.RowadApplication;
import java.nio.file.Path;
import java.sql.DriverManager;

/** A real application JVM, restricted to this qualification's owned database. */
public final class StartupResilienceProbe {
    public static void main(String[] arguments) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        String run = System.getenv("ROWAD_STARTUP_RESILIENCE_RUN_ID");
        if (run == null || !run.matches("[a-f0-9]{32}")) throw new IllegalStateException("Missing run identity");
        String prefix = "--spring.datasource.url=";
        String url = java.util.Arrays.stream(arguments).filter(a -> a.startsWith(prefix))
                .map(a -> a.substring(prefix.length())).findFirst().orElseThrow();
        if (!url.matches("jdbc:postgresql://127\\.0\\.0\\.1:55435/rowad_startup_"
                + run.substring(0, 8) + "_[1-9]")) throw new IllegalStateException("Unsafe startup database");
        try (var connection = DriverManager.getConnection(url, "rowad_migrator", "disposable-trust-only");
                var statement = connection.createStatement(); var result = statement.executeQuery("SHOW data_directory")) {
            if (!result.next() || !Path.of(result.getString(1)).toRealPath().equals(
                    Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath())) {
                throw new IllegalStateException("Wrong physical startup server");
            }
        }
        RowadApplication.main(arguments);
    }
}

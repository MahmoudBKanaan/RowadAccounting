package com.rowad.testing;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DisposableDatabaseGuardTests {
    private static final String SAFE_URL =
            "jdbc:postgresql://127.0.0.1:55435/rowad_test_0205";
    private static final Path SAFE_DIR =
            Path.of("C:/RowadBuildCache/disposable/02-05-postgres");

    @Test
    void permitsOnlyTheNamedLoopbackDisposableTarget() {
        assertDoesNotThrow(() -> DisposableDatabaseGuard.assertInputSafe(SAFE_URL, SAFE_DIR));
        assertDoesNotThrow(() -> DisposableDatabaseGuard.assertInputSafe(SAFE_URL,
                Path.of("C:/RowadBuildCache/disposable/backend-full-suite/"
                        + "0123456789abcdef0123456789abcdef/cluster")));
    }

    @Test
    void rejectsProductionDatabaseNameAndPort() {
        assertThrows(IllegalStateException.class, () -> DisposableDatabaseGuard.assertInputSafe(
                "jdbc:postgresql://127.0.0.1:5432/rowad", SAFE_DIR));
    }

    @Test
    void rejectsProductionAndSyncedDirectories() {
        assertThrows(IllegalStateException.class, () -> DisposableDatabaseGuard.assertInputSafe(
                SAFE_URL, Path.of("C:/RowadData/pgdata")));
        assertThrows(IllegalStateException.class, () -> DisposableDatabaseGuard.assertInputSafe(
                SAFE_URL, Path.of("C:/Users/test/OneDrive/rowad_pgdata")));
    }
}

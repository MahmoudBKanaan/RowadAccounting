package com.rowad.documents;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.UUID;

/** Test-only fresh-process reader: no application classes, templates or asset files on its classpath. */
public final class HistoricalSnapshotRendererProbe {
    private HistoricalSnapshotRendererProbe() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 4 || !args[0].matches("jdbc:postgresql://127\\.0\\.0\\.1:55435/"
                + "rowad_test_0205\\?currentSchema=rowad_document_fixture_[0-9a-f]{32}")) {
            throw new IllegalArgumentException("Only the isolated disposable document fixture is allowed");
        }
        String base = System.getenv("ROWAD_DB_URL");
        if (!"jdbc:postgresql://127.0.0.1:55435/rowad_test_0205".equals(base)
                || !"C:\\RowadBuildCache\\disposable\\02-05-postgres".equalsIgnoreCase(
                    System.getenv("ROWAD_TEST_CLUSTER_DIR"))) {
            throw new IllegalStateException("Disposable database guard failed");
        }
        UUID invoiceId = UUID.fromString(args[1]);
        UUID receiptId = UUID.fromString(args[2]);
        Path expectedRoot = Path.of("C:/RowadBuildCache/disposable").toRealPath();
        Path output = Path.of(args[3]).toRealPath();
        if (!output.startsWith(expectedRoot) || output.equals(expectedRoot)) {
            throw new IllegalArgumentException("Unsafe renderer output directory");
        }
        Class.forName("org.postgresql.Driver");
        try (Connection db = DriverManager.getConnection(args[0],
                System.getenv("ROWAD_DB_RUNTIME_USER"),
                System.getenv("ROWAD_DB_RUNTIME_PASSWORD"))) {
            reproduce(db, "invoice", invoiceId, output.resolve("invoice.html"));
            reproduce(db, "receipt", receiptId, output.resolve("receipt.html"));
        }
    }

    private static void reproduce(Connection db, String table, UUID id, Path output)
            throws Exception {
        // The two table names are fixed call-site literals, never user/process input.
        if (!"invoice".equals(table) && !"receipt".equals(table)) throw new IllegalArgumentException();
        try (PreparedStatement query = db.prepareStatement(
                "SELECT snapshot_html FROM " + table + " WHERE id=?")) {
            query.setObject(1, id);
            try (ResultSet row = query.executeQuery()) {
                if (!row.next()) throw new IllegalStateException("Historical snapshot is missing");
                String html = row.getString(1);
                if (row.next() || !html.contains("data:font/ttf;base64,")
                        || !html.contains("data:image/png;base64,")) {
                    throw new IllegalStateException("Historical document lacks retained assets");
                }
                Files.write(output, html.getBytes(StandardCharsets.UTF_8));
            }
        }
    }
}

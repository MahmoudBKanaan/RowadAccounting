package com.rowad.operations;

import com.rowad.documents.DocumentPdfRenderer;
import com.rowad.reporting.ReportArtifactStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Component;

/** Read-only aggregates from implemented stores. No identities, job payloads or diagnostics leave here. */
@Component
public final class OperationalSignals {
    private final JdbcTemplate jdbc;
    private final DocumentPdfRenderer renderer;
    private final ReportArtifactStore exports;
    private final Clock clock;

    public OperationalSignals(JdbcTemplate jdbc, DocumentPdfRenderer renderer,
            ReportArtifactStore exports, Clock clock) {
        this.jdbc = jdbc;
        this.renderer = renderer;
        this.exports = exports;
        this.clock = clock;
    }

    public record Jobs(String availability, Instant measuredAtUtc, Long failed,
            Long retrying, Long queued, Long running, Long expiredLeases, Long overdueDueWork,
            Instant oldestActiveAtUtc, Instant lastProblemUpdateAtUtc, long delayWarningSeconds) {}
    public record Logins(String availability, Instant measuredAtUtc, Long failuresInActiveIpWindows,
            Long blockedIpWindows, Long blockedUsernameWindows, long windowSeconds) {}
    public record Status(String rendererConfiguration, String exportStorageConfiguration,
            Jobs documents, Jobs exports, Logins logins) {}

    private static final String JOBS_SQL = """
            SELECT count(*) FILTER (WHERE state='FAILED') AS failed,
                   count(*) FILTER (WHERE state='RETRY') AS retrying,
                   count(*) FILTER (WHERE state IN ('PENDING','RETRY')) AS queued,
                   count(*) FILTER (WHERE state='RUNNING') AS running,
                   count(*) FILTER (WHERE state='RUNNING' AND lease_expires_at<=clock_timestamp()) AS expired,
                   count(*) FILTER (WHERE state IN ('PENDING','RETRY')
                       AND next_attempt_at<=clock_timestamp()-INTERVAL '5 minutes') AS overdue,
                   min(created_at) FILTER (WHERE state IN ('PENDING','RETRY','RUNNING')) AS oldest,
                   max(updated_at) FILTER (WHERE state='FAILED' OR last_error_code IS NOT NULL) AS problem
            FROM %s
            """;
    private static final String LOGINS_SQL = """
            SELECT coalesce(sum(failure_count) FILTER (WHERE scope='IP'
                       AND window_started_at>clock_timestamp()-INTERVAL '15 minutes'),0) AS failures,
                   count(*) FILTER (WHERE scope='IP' AND blocked_until>clock_timestamp()) AS blocked_ip,
                   count(*) FILTER (WHERE scope='USERNAME' AND blocked_until>clock_timestamp()) AS blocked_user
            FROM login_throttle
            WHERE updated_at>clock_timestamp()-INTERVAL '15 minutes'
               OR blocked_until>clock_timestamp()
            """;

    public Status read() {
        String rendererState;
        String exportState;
        try { rendererState = renderer.isConfigured() ? "CONFIGURED" : "NOT_CONFIGURED"; }
        catch (RuntimeException unavailable) { rendererState = "UNAVAILABLE"; }
        try { exportState = exports.isConfigured() ? "CONFIGURED" : "NOT_CONFIGURED"; }
        catch (RuntimeException unavailable) { exportState = "UNAVAILABLE"; }
        return new Status(rendererState, exportState, jobs("document_job"), jobs("report_job"), logins());
    }

    private Jobs jobs(String table) {
        // Both names are private constants; no request value can select a relation.
        try {
            return query(JOBS_SQL.formatted(table), row -> {
                if (!row.next()) throw new SQLException("Missing aggregate");
                return new Jobs("CURRENT", clock.instant(), row.getLong("failed"),
                        row.getLong("retrying"), row.getLong("queued"), row.getLong("running"),
                        row.getLong("expired"), row.getLong("overdue"),
                        instant(row, "oldest"), instant(row, "problem"), 300);
            });
        } catch (RuntimeException unavailable) {
            return new Jobs("UNAVAILABLE", null, null, null, null, null, null, null, null, null, 300);
        }
    }

    private Logins logins() {
        try {
            return query(LOGINS_SQL, row -> {
                if (!row.next()) throw new SQLException("Missing aggregate");
                return new Logins("CURRENT", clock.instant(), row.getLong("failures"),
                        row.getLong("blocked_ip"), row.getLong("blocked_user"), 900);
            });
        } catch (RuntimeException unavailable) {
            return new Logins("UNAVAILABLE", null, null, null, null, 900);
        }
    }

    private <T> T query(String sql, ResultSetExtractor<T> extract) {
        return jdbc.query(connection -> {
            var statement = connection.prepareStatement(sql);
            statement.setQueryTimeout(3);
            return statement;
        }, extract);
    }

    private static Instant instant(ResultSet row, String name) throws SQLException {
        Timestamp timestamp = row.getTimestamp(name);
        return timestamp == null ? null : timestamp.toInstant();
    }
}

package com.rowad.operations;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Component;

/** Read-only aggregates of existing delivery/cleanup queues and PostgreSQL maintenance statistics. */
@Component
public final class MaintenanceSignals {
    private final JdbcTemplate jdbc;
    private final Clock clock;
    public MaintenanceSignals(JdbcTemplate jdbc, Clock clock) { this.jdbc = jdbc; this.clock = clock; }
    public record Queue(String availability, Instant measuredAtUtc, Long pending, Long retrying,
            Long expiredLeases, Long overdueDueWork, Instant oldestPendingAtUtc) {}
    public record Expiry(String availability, Instant measuredAtUtc, Long uploads, Long reportDatasets,
            Long reportArtifacts, Long completedIdempotency, Long expiredInProgressIdempotency,
            Long deliveryEvents) {}
    public record Database(String availability, Instant measuredAtUtc, Boolean autovacuumEnabled,
            Long maximumTransactionAge, Long freezeMaxAge, Long estimatedDeadTuples,
            Long tableCount, Long tablesWithoutVacuumObservation, Instant lastVacuumAtUtc,
            Instant lastAnalyzeAtUtc, Instant statisticsResetAtUtc) {}
    public record Status(Queue fileCleanup, Queue eventDelivery, Expiry expiry, Database database) {}

    private static final String FILE_SQL = """
            SELECT count(*) AS pending, count(*) FILTER (WHERE attempts>0) AS retrying,
                0::bigint AS expired,
                count(*) FILTER (WHERE not_before<=clock_timestamp()-INTERVAL '5 minutes') AS overdue,
                min(created_at) AS oldest FROM file_cleanup_job
            """;
    private static final String EVENTS_SQL = """
            SELECT count(*) FILTER (WHERE d.state IN ('PENDING','RETRY','CLAIMED')) AS pending,
                count(*) FILTER (WHERE d.state='RETRY') AS retrying,
                count(*) FILTER (WHERE d.state='CLAIMED' AND d.lease_expires_at<=clock_timestamp()) AS expired,
                count(*) FILTER (WHERE d.state IN ('PENDING','RETRY')
                    AND d.next_attempt_at<=clock_timestamp()-INTERVAL '5 minutes') AS overdue,
                min(e.created_at) FILTER (WHERE d.state IN ('PENDING','RETRY','CLAIMED')) AS oldest
            FROM event_dispatch d JOIN domain_event e USING(event_id)
            """;
    private static final String EXPIRY_SQL = """
            SELECT (SELECT count(*) FROM temporary_upload WHERE expires_at<=clock_timestamp()) AS uploads,
                (SELECT count(*) FROM report_job_dataset WHERE discard_after<=clock_timestamp()) AS datasets,
                (SELECT count(*) FROM report_job WHERE state='READY' AND expires_at<=clock_timestamp()) AS artifacts,
                (SELECT count(*) FROM idempotency_record WHERE state='COMPLETED' AND expires_at<=clock_timestamp()) AS completed,
                (SELECT count(*) FROM idempotency_record WHERE state='IN_PROGRESS' AND expires_at<=clock_timestamp()) AS in_progress,
                (SELECT count(*) FROM domain_event WHERE created_at<clock_timestamp()-INTERVAL '7 days') AS events
            """;
    private static final String DATABASE_SQL = """
            SELECT current_setting('autovacuum')::boolean AS enabled,
                (SELECT max(age(datfrozenxid))::bigint FROM pg_database) AS xid_age,
                current_setting('autovacuum_freeze_max_age')::bigint AS freeze_age,
                coalesce(sum(n_dead_tup),0)::bigint AS dead, count(*) AS tables,
                count(*) FILTER (WHERE last_vacuum IS NULL AND last_autovacuum IS NULL) AS unobserved,
                max(greatest(last_vacuum,last_autovacuum)) AS vacuum_at,
                max(greatest(last_analyze,last_autoanalyze)) AS analyze_at,
                (SELECT stats_reset FROM pg_stat_database WHERE datname=current_database()) AS reset_at
            FROM pg_stat_user_tables
            """;
    public Status read() {
        return new Status(queue(FILE_SQL), queue(EVENTS_SQL), expiry(), database());
    }
    private Queue queue(String sql) {
        try { return query(sql, row -> {
            if (!row.next()) throw new SQLException("Missing aggregate");
            return new Queue("CURRENT", clock.instant(), row.getLong("pending"), row.getLong("retrying"),
                    row.getLong("expired"), row.getLong("overdue"), instant(row,"oldest"));
        }); } catch (RuntimeException unavailable) { return new Queue("UNAVAILABLE", null, null, null, null, null, null); }
    }
    private Expiry expiry() {
        try { return query(EXPIRY_SQL, row -> {
            if (!row.next()) throw new SQLException("Missing aggregate");
            return new Expiry("CURRENT", clock.instant(), row.getLong("uploads"), row.getLong("datasets"),
                    row.getLong("artifacts"), row.getLong("completed"), row.getLong("in_progress"), row.getLong("events"));
        }); } catch (RuntimeException unavailable) { return new Expiry("UNAVAILABLE", null, null, null, null, null, null, null); }
    }
    private Database database() {
        try { return query(DATABASE_SQL, row -> {
            if (!row.next()) throw new SQLException("Missing aggregate");
            return new Database("CURRENT", clock.instant(), row.getBoolean("enabled"), row.getLong("xid_age"),
                    row.getLong("freeze_age"), row.getLong("dead"), row.getLong("tables"), row.getLong("unobserved"),
                    instant(row,"vacuum_at"), instant(row,"analyze_at"), instant(row,"reset_at"));
        }); } catch (RuntimeException unavailable) { return new Database("UNAVAILABLE", null, null, null, null, null, null, null, null, null, null); }
    }
    private <T> T query(String sql, ResultSetExtractor<T> extractor) {
        return jdbc.query(connection -> { var statement=connection.prepareStatement(sql);
            statement.setQueryTimeout(3); return statement; }, extractor);
    }
    private static Instant instant(ResultSet row, String name) throws SQLException {
        Timestamp value=row.getTimestamp(name); return value==null ? null : value.toInstant();
    }
}

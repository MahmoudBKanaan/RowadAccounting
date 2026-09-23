package com.rowad.notifications;

import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.operations.LocalWorkRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Deletes only expired delivery facts, in bounded maintenance-aware batches. */
@Component
public class EventRetentionWorker {
    private static final int BATCH = 500;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final BusinessMutationInterceptor mutations;
    private final LocalWorkRegistry localWork;
    private final Clock clock;

    public EventRetentionWorker(JdbcTemplate jdbc, TransactionTemplate transactions,
            BusinessMutationInterceptor mutations, LocalWorkRegistry localWork, Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.mutations = mutations;
        this.localWork = localWork;
        this.clock = clock;
    }

    @Scheduled(initialDelayString = "${rowad.events.retention-initial-ms:300000}",
            fixedDelayString = "${rowad.events.retention-poll-ms:3600000}")
    public void scheduled() { runOnce(); }

    public int runOnce() {
        LocalWorkRegistry.Ticket ticket = localWork.tryEnter();
        if (ticket == null) return 0;
        try (ticket) {
            try {
                return transactions.execute(status -> deleteBatch());
            } catch (BusinessRuleException unavailable) {
                if ("LOCAL_MAINTENANCE".equals(unavailable.code())) return 0;
                throw unavailable;
            }
        }
    }

    private int deleteBatch() {
        mutations.admit();
        record Deleted(int count, long maximum) {}
        Deleted deleted = jdbc.queryForObject("WITH expired AS (SELECT event_id FROM domain_event "
                        + "WHERE created_at < ? ORDER BY created_at,event_id LIMIT ?), "
                        + "removed AS (DELETE FROM domain_event WHERE event_id IN "
                        + "(SELECT event_id FROM expired) RETURNING event_id) "
                        + "SELECT count(*)::integer,COALESCE(MAX(event_id),0) FROM removed",
                (row, index) -> new Deleted(row.getInt(1), row.getLong(2)),
                Timestamp.from(clock.instant().minus(7, ChronoUnit.DAYS)), BATCH);
        if (deleted == null || deleted.count() == 0) return 0;
        // The watermark and deletions commit together. A conservative gap is
        // preferable to silently claiming a complete replay after expiry.
        jdbc.update("UPDATE event_retention_state SET deleted_through_event_id="
                + "GREATEST(deleted_through_event_id,?),updated_at=? WHERE singleton_id=1",
                deleted.maximum(), Timestamp.from(clock.instant()));
        return deleted.count();
    }
}

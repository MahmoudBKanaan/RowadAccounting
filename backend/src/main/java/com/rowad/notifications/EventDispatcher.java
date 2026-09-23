package com.rowad.notifications;

import com.rowad.operations.LocalWorkRegistry;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** PostgreSQL-only, at-least-once dispatcher. Business mutations are never retried here. */
@Component
public class EventDispatcher {
    private static final int MAX_BATCH = 25;
    private static final int LEASE_SECONDS = 30;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final LocalWorkRegistry localWork;

    public EventDispatcher(JdbcTemplate jdbc, PlatformTransactionManager manager,
            LocalWorkRegistry localWork) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
        this.localWork = localWork;
    }

    private record Claim(long eventId, UUID token, int attempts) {}

    private Claim claim() {
        return transactions.execute(status -> {
            UUID token = UUID.randomUUID();
            List<Claim> found = jdbc.query("WITH candidate AS (SELECT event_id FROM event_dispatch "
                    + "WHERE (state IN ('PENDING', 'RETRY') AND next_attempt_at <= clock_timestamp()) "
                    + "OR (state = 'CLAIMED' AND lease_expires_at <= clock_timestamp()) "
                    + "ORDER BY event_id LIMIT 1 FOR UPDATE SKIP LOCKED) "
                    + "UPDATE event_dispatch d SET state = 'CLAIMED', attempts = d.attempts + 1, "
                    + "claim_token = ?, claimed_at = clock_timestamp(), "
                    + "lease_expires_at = clock_timestamp() + (? * INTERVAL '1 second'), "
                    + "next_attempt_at = NULL, updated_at = clock_timestamp() "
                    + "FROM candidate c WHERE d.event_id = c.event_id "
                    + "RETURNING d.event_id, d.claim_token, d.attempts",
                    (row, index) -> new Claim(row.getLong(1), row.getObject(2, UUID.class),
                            row.getInt(3)), token, LEASE_SECONDS);
            return found.isEmpty() ? null : found.getFirst();
        });
    }

    private static final RowMapper<EventEnvelope> EVENT_MAPPER = (row, index) -> event(row);

    private static EventEnvelope event(ResultSet row) throws SQLException {
        return new EventEnvelope(row.getLong("event_id"), row.getString("event_type"),
                row.getObject("entity_id", UUID.class), row.getLong("entity_version"),
                row.getObject("owner_user_id", UUID.class),
                EventEnvelope.RecipientScope.valueOf(row.getString("recipient_scope")),
                row.getObject("recipient_user_id", UUID.class),
                row.getObject("recipient_role_id", UUID.class),
                row.getTimestamp("created_at").toInstant());
    }

    private EventEnvelope load(long eventId) {
        List<EventEnvelope> rows = jdbc.query("SELECT event_id, event_type, entity_id, "
                + "entity_version, owner_user_id, recipient_scope, recipient_user_id, "
                + "recipient_role_id, created_at FROM domain_event WHERE event_id = ?",
                EVENT_MAPPER, eventId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** Claims at most 25 committed events. A failure only reschedules delivery. */
    public int dispatchBatch(EventDeliveryGateway gateway) {
        if (gateway == null) throw new IllegalArgumentException("A real delivery gateway is required");
        return dispatchBatch(gateway, MAX_BATCH);
    }

    public int dispatchBatch(EventDeliveryGateway gateway, int limit) {
        if (gateway == null || limit < 1 || limit > MAX_BATCH) {
            throw new IllegalArgumentException("Invalid event dispatch batch");
        }
        LocalWorkRegistry.Ticket ticket = localWork.tryEnter();
        if (ticket == null) return 0;
        try (ticket) {
            return dispatchAdmittedBatch(gateway, limit);
        }
    }

    private int dispatchAdmittedBatch(EventDeliveryGateway gateway, int limit) {
        int claimed = 0;
        for (; claimed < limit; claimed++) {
            Claim claim = claim();
            if (claim == null) break;
            EventEnvelope event = load(claim.eventId());
            if (event == null) continue; // Retention may have removed the event.
            try {
                gateway.deliver(event);
                acknowledge(claim);
            } catch (Exception failure) {
                reschedule(claim);
            }
        }
        return claimed;
    }

    private void acknowledge(Claim claim) {
        transactions.executeWithoutResult(status -> jdbc.update(
                "UPDATE event_dispatch SET state = 'DELIVERED', claim_token = NULL, "
                + "lease_expires_at = NULL, delivered_at = clock_timestamp(), "
                + "updated_at = clock_timestamp(), last_error_code = NULL "
                + "WHERE event_id = ? AND state = 'CLAIMED' AND claim_token = ?",
                claim.eventId(), claim.token()));
    }

    private void reschedule(Claim claim) {
        int delaySeconds = Math.min(300, 1 << Math.min(8, claim.attempts()));
        transactions.executeWithoutResult(status -> jdbc.update(
                "UPDATE event_dispatch SET state = 'RETRY', claim_token = NULL, "
                + "lease_expires_at = NULL, next_attempt_at = "
                + "clock_timestamp() + (? * INTERVAL '1 second'), "
                + "last_error_code = 'DELIVERY_FAILED', updated_at = clock_timestamp() "
                + "WHERE event_id = ? AND state = 'CLAIMED' AND claim_token = ?",
                delaySeconds, claim.eventId(), claim.token()));
    }
}

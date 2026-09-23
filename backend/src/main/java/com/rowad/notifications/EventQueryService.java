package com.rowad.notifications;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads committed outbox facts; payload JSON is intentionally never selected. */
@Service
public class EventQueryService {
    private final JdbcTemplate jdbc;

    public EventQueryService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional(readOnly = true)
    public long highWaterMark() {
        Long value = jdbc.queryForObject("SELECT COALESCE(MAX(event_id), 0) FROM domain_event", Long.class);
        return value == null ? 0 : value;
    }

    @Transactional(readOnly = true)
    public List<EventEnvelope> after(long eventId) {
        return jdbc.query("SELECT event_id, event_type, entity_id, entity_version, "
                + "owner_user_id, recipient_scope, recipient_user_id, recipient_role_id, created_at "
                + "FROM domain_event WHERE event_id > ? ORDER BY event_id LIMIT 100",
                (row, index) -> map(row), eventId);
    }

    private static EventEnvelope map(ResultSet row) throws SQLException {
        return new EventEnvelope(row.getLong("event_id"), row.getString("event_type"),
                row.getObject("entity_id", java.util.UUID.class), row.getLong("entity_version"),
                row.getObject("owner_user_id", java.util.UUID.class),
                EventEnvelope.RecipientScope.valueOf(row.getString("recipient_scope")),
                row.getObject("recipient_user_id", java.util.UUID.class),
                row.getObject("recipient_role_id", java.util.UUID.class),
                row.getTimestamp("created_at").toInstant());
    }
}

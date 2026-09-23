package com.rowad.notifications;

import com.rowad.shared.validation.ApiInputException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Resolves a replay cursor against the durable seven-day retention boundary. */
@Service
public class EventReplayService {
    private final JdbcTemplate jdbc;

    public EventReplayService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record Position(long cursor, long highWater, boolean gap) {}

    @Transactional(readOnly = true)
    public Position position(String raw) {
        long deletedThrough = jdbc.queryForObject(
                "SELECT deleted_through_event_id FROM event_retention_state WHERE singleton_id=1",
                Long.class);
        long latest = jdbc.queryForObject(
                "SELECT COALESCE(MAX(event_id),0) FROM domain_event", Long.class);
        long highWater = Math.max(deletedThrough, latest);
        if (raw == null || raw.isBlank()) return new Position(highWater, highWater, false);
        if (!raw.matches("[0-9]{1,19}")) throw invalid();
        try {
            long requested = Long.parseLong(raw);
            if (requested > highWater) throw invalid();
            if (requested < deletedThrough) return new Position(highWater, highWater, true);
            return new Position(requested, highWater, false);
        } catch (NumberFormatException invalid) { throw invalid(); }
    }

    private static ApiInputException invalid() {
        return ApiInputException.malformed("EVENT_CURSOR_INVALID", "معرّف آخر إشعار غير صالح.");
    }
}

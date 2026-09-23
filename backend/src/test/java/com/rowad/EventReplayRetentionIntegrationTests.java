package com.rowad;

import com.rowad.notifications.EventReplayService;
import com.rowad.notifications.EventRetentionWorker;
import com.rowad.operations.MaintenanceService;
import com.rowad.shared.validation.ApiInputException;
import com.rowad.testing.DisposableDatabaseGuard;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class EventReplayRetentionIntegrationTests {
    @DynamicPropertySource
    static void refuseNonDisposableDatabaseBeforeContextStarts(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private EventReplayService replay;
    @Autowired private EventRetentionWorker retention;
    @Autowired private MaintenanceService maintenance;
    private Long recentEvent;
    private UUID maintenanceToken;

    private long event(Instant when) {
        UUID role = jdbc.queryForObject("SELECT id FROM app_role WHERE code='TECHNICIAN'", UUID.class);
        return jdbc.queryForObject("INSERT INTO domain_event(event_type,entity_id,entity_version,"
                + "recipient_scope,recipient_role_id,created_at) VALUES "
                + "('TASK_CREATED',?,0,'ROLE',?,?) RETURNING event_id", Long.class,
                UUID.randomUUID(), role, Timestamp.from(when));
    }

    @AfterEach
    void cleanup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        if (maintenanceToken != null) maintenance.release(maintenanceToken, true);
        if (recentEvent != null) jdbc.update("DELETE FROM domain_event WHERE event_id=?", recentEvent);
    }

    @Test
    void sevenDayCleanupPausesForBackupAndSignalsExpiredReplayEvenWhenQueueEmpties() {
        long old = event(Instant.now().minus(8, ChronoUnit.DAYS));
        recentEvent = event(Instant.now().minus(6, ChronoUnit.DAYS));
        maintenanceToken = maintenance.prepare("EVENT_RETENTION_TEST");
        maintenance.quiesce(maintenanceToken);
        assertEquals(0, retention.runOnce());
        assertEquals(1L, jdbc.queryForObject(
                "SELECT count(*) FROM domain_event WHERE event_id=?", Long.class, old));
        maintenance.release(maintenanceToken, true);
        maintenanceToken = null;
        assertTrue(retention.runOnce() >= 1);
        assertEquals(0L, jdbc.queryForObject(
                "SELECT count(*) FROM domain_event WHERE event_id=?", Long.class, old));
        assertEquals(1L, jdbc.queryForObject(
                "SELECT count(*) FROM domain_event WHERE event_id=?", Long.class, recentEvent));
        assertTrue(replay.position(Long.toString(old - 1)).gap());
        assertFalse(replay.position(Long.toString(old)).gap());
        assertEquals(recentEvent.longValue(), replay.position(null).cursor());
        jdbc.update("DELETE FROM domain_event WHERE event_id=?", recentEvent);
        recentEvent = null;
        assertTrue(replay.position("0").gap());
        assertEquals(old, replay.position(null).highWater());
        assertThrows(ApiInputException.class, () -> replay.position("not-a-number"));
    }
}

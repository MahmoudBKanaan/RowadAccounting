package com.rowad;

import com.rowad.notifications.DomainEventWriter;
import com.rowad.notifications.EventDispatchWorker;
import com.rowad.notifications.EventDispatcher;
import com.rowad.notifications.EventEnvelope;
import com.rowad.notifications.EventRecipientPolicy;
import com.rowad.testing.DisposableDatabaseGuard;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class EventOutboxIntegrationTests {
    @DynamicPropertySource
    static void refuseNonDisposableDatabaseBeforeContextStarts(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private DomainEventWriter writer;
    @Autowired private EventDispatcher dispatcher;
    @Autowired private EventDispatchWorker worker;
    @Autowired private EventRecipientPolicy recipients;
    @Autowired private PlatformTransactionManager manager;
    private final List<Long> events = new ArrayList<>();
    private final List<UUID> tasks = new ArrayList<>();
    private final List<UUID> files = new ArrayList<>();
    private final List<UUID> users = new ArrayList<>();

    private UUID role(String code) {
        return jdbc.queryForObject("SELECT id FROM app_role WHERE code = ?", UUID.class, code);
    }

    private long write(UUID entity, UUID role) {
        long id = new TransactionTemplate(manager).execute(status -> writer.write(
                DomainEventWriter.Type.TASK_CREATED, entity, 0, null,
                EventEnvelope.RecipientScope.ROLE, null, role));
        events.add(id);
        return id;
    }

    private String state(long id) {
        return jdbc.queryForObject("SELECT state FROM event_dispatch WHERE event_id = ?",
                String.class, id);
    }

    @AfterEach
    void cleanOnlyTestFixtures() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        for (long event : events) jdbc.update("DELETE FROM domain_event WHERE event_id = ?", event);
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            for (UUID task : tasks) jdbc.update("DELETE FROM task_attachment WHERE task_id = ?", task);
            for (UUID task : tasks) jdbc.update("DELETE FROM production_task WHERE id = ?", task);
        });
        for (UUID file : files) jdbc.update("DELETE FROM file_object WHERE id = ?", file);
        for (UUID user : users) {
            jdbc.update("DELETE FROM user_role WHERE user_id = ?", user);
            jdbc.update("DELETE FROM app_user WHERE id = ?", user);
        }
    }

    @Test
    void rollbackLeavesNeitherEventNorOutboxAndUncommittedEventIsNotClaimed() throws Exception {
        UUID entity = UUID.randomUUID();
        UUID technicianRole = role("TECHNICIAN");
        assertThrows(IllegalStateException.class, () -> new TransactionTemplate(manager).execute(status -> {
            writer.write(DomainEventWriter.Type.TASK_CREATED, entity, 0, null,
                    EventEnvelope.RecipientScope.ROLE, null, technicianRole);
            throw new IllegalStateException("rollback");
        }));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM domain_event WHERE entity_id = ?",
                Integer.class, entity));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM event_dispatch d "
                + "JOIN domain_event e ON e.event_id = d.event_id WHERE e.entity_id = ?",
                Integer.class, entity));
        assertThrows(IllegalTransactionStateException.class, () -> writer.write(
                DomainEventWriter.Type.TASK_CREATED, entity, 0, null,
                EventEnvelope.RecipientScope.ROLE, null, technicianRole));

        CountDownLatch inserted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var future = pool.submit(() -> new TransactionTemplate(manager).execute(status -> {
                long id = writer.write(DomainEventWriter.Type.TASK_CREATED, entity, 0, null,
                        EventEnvelope.RecipientScope.ROLE, null, technicianRole);
                inserted.countDown();
                try { assertTrue(release.await(10, TimeUnit.SECONDS)); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
                return id;
            }));
            assertTrue(inserted.await(10, TimeUnit.SECONDS));
            assertEquals(0, dispatcher.dispatchBatch(event -> { throw new AssertionError("uncommitted"); }));
            release.countDown();
            long committed = future.get(10, TimeUnit.SECONDS);
            events.add(committed);
            assertEquals("PENDING", state(committed));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void failedDeliveryRetriesAndCrashLeaseCanBeReclaimedWithoutBusinessMutation() {
        long first = write(UUID.randomUUID(), role("TECHNICIAN"));
        worker.poll(); // No transport exists: pending is not mislabeled delivered.
        assertEquals("PENDING", state(first));
        assertEquals(1, dispatcher.dispatchBatch(event -> { throw new Exception("offline"); }, 1));
        assertEquals("RETRY", state(first));
        assertEquals("DELIVERY_FAILED", jdbc.queryForObject(
                "SELECT last_error_code FROM event_dispatch WHERE event_id = ?", String.class, first));
        jdbc.update("UPDATE event_dispatch SET next_attempt_at = clock_timestamp() - INTERVAL '1 second' "
                + "WHERE event_id = ?", first);
        AtomicInteger delivered = new AtomicInteger();
        assertEquals(1, dispatcher.dispatchBatch(event -> delivered.incrementAndGet(), 1));
        assertEquals(1, delivered.get());
        assertEquals("DELIVERED", state(first));
        assertEquals(2, jdbc.queryForObject("SELECT attempts FROM event_dispatch WHERE event_id = ?",
                Integer.class, first));

        long second = write(UUID.randomUUID(), role("TECHNICIAN"));
        assertThrows(AssertionError.class, () -> dispatcher.dispatchBatch(event -> {
            throw new AssertionError("process died after claim");
        }, 1));
        assertEquals("CLAIMED", state(second));
        jdbc.update("UPDATE event_dispatch SET claimed_at = clock_timestamp() - INTERVAL '60 seconds', "
                + "lease_expires_at = clock_timestamp() - INTERVAL '1 second' WHERE event_id = ?", second);
        assertEquals(1, dispatcher.dispatchBatch(event -> delivered.incrementAndGet(), 1));
        assertEquals("DELIVERED", state(second));
        assertEquals(2, jdbc.queryForObject("SELECT attempts FROM event_dispatch WHERE event_id = ?",
                Integer.class, second));
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM domain_event WHERE event_id IN (?, ?)",
                Integer.class, first, second));
    }

    @Test
    void recipientCheckUsesCurrentRoleActiveFlagGrantAndEntityOwnership() {
        UUID creator = user("EMPLOYEE");
        UUID technician = user("TECHNICIAN");
        UUID cashier = user("CASHIER");
        UUID otherEmployee = user("EMPLOYEE");
        UUID task = UUID.randomUUID();
        UUID file = UUID.randomUUID();
        tasks.add(task);
        files.add(file);
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            jdbc.update("INSERT INTO production_task (id, number_value, created_by, title) "
                    + "VALUES (?, nextval('task_number_seq'), ?, 'مهمة اختبار')", task, creator);
            jdbc.update("INSERT INTO file_object (id, storage_key, original_name, byte_size, "
                    + "mime_classification, sha256, uploader_id, verified_at) "
                    + "VALUES (?, ?, 'design.pdf', 100, 'application/pdf', ?, ?, CURRENT_TIMESTAMP)",
                    file, UUID.randomUUID(), "a".repeat(64), creator);
            jdbc.update("INSERT INTO task_attachment (task_id, file_id, attached_by, kind, position) "
                    + "VALUES (?, ?, ?, 'DESIGN', 1)", task, file, creator);
        });
        long id = write(task, role("TECHNICIAN"));
        EventEnvelope envelope = new EventEnvelope(id, "TASK_CREATED", task, 0, creator,
                EventEnvelope.RecipientScope.ROLE, null, role("TECHNICIAN"), java.time.Instant.now());
        assertTrue(recipients.mayReceive(technician, envelope));
        assertFalse(recipients.mayReceive(creator, envelope));
        EventEnvelope ownerNotice = new EventEnvelope(id, "TASK_CREATED", task, 0, creator,
                EventEnvelope.RecipientScope.OWNER, null, null, java.time.Instant.now());
        assertTrue(recipients.mayReceive(creator, ownerNotice));
        assertTrue(recipients.mayReceive(cashier, ownerNotice));
        assertTrue(recipients.mayReceive(technician, ownerNotice));
        assertFalse(recipients.mayReceive(otherEmployee, ownerNotice));
        EventEnvelope unknown = new EventEnvelope(id, "TASK_UNLISTED", task, 0, creator,
                EventEnvelope.RecipientScope.ROLE, null, role("TECHNICIAN"), java.time.Instant.now());
        assertFalse(recipients.mayReceive(technician, unknown));
        jdbc.update("DELETE FROM user_role WHERE user_id = ?", technician);
        assertFalse(recipients.mayReceive(technician, envelope));
        jdbc.update("INSERT INTO user_role (id, user_id, role_id) VALUES (?, ?, ?)",
                UUID.randomUUID(), technician, role("TECHNICIAN"));
        jdbc.update("UPDATE app_user SET active = false WHERE id = ?", technician);
        assertFalse(recipients.mayReceive(technician, envelope));
    }

    private UUID user(String roleCode) {
        UUID id = UUID.randomUUID();
        String name = "outbox" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user (id, username, normalized_username, display_name, password_hash) "
                + "VALUES (?, ?, ?, 'اختبار إشعار', 'test-only-hash')", id, name, name);
        jdbc.update("INSERT INTO user_role (id, user_id, role_id) VALUES (?, ?, ?)",
                UUID.randomUUID(), id, role(roleCode));
        users.add(id);
        return id;
    }
}

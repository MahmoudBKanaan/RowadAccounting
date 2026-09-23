package com.rowad.notifications;

import com.rowad.testing.DisposableDatabaseGuard;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

/** Rechecks current account and grants for every attempted event delivery. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class EventAuthorizationITTests {
    @DynamicPropertySource
    static void disposableOnly(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private EventRecipientPolicy recipients;

    @Test void technicianSeesTaskHintsButNeverFinancialHintsOrAmounts() {
        UUID owner = user("EMPLOYEE");
        UUID technician = user("TECHNICIAN");
        UUID cashier = user("CASHIER");
        UUID task = task(owner);
        UUID order = order(owner);
        UUID technicianRole = role("TECHNICIAN");
        EventEnvelope taskNotice = notice("TASK_CREATED", task, owner,
                EventEnvelope.RecipientScope.ROLE, null, technicianRole);
        EventEnvelope paid = notice("ORDER_PAID", order, owner,
                EventEnvelope.RecipientScope.OWNER, null, null);
        EventEnvelope refunded = notice("ORDER_REFUNDED", order, owner,
                EventEnvelope.RecipientScope.OWNER, null, null);

        assertTrue(recipients.mayReceive(technician, taskNotice));
        assertFalse(recipients.mayReceive(technician, paid));
        assertFalse(recipients.mayReceive(technician, refunded));
        assertTrue(recipients.mayReceive(owner, paid));
        assertTrue(recipients.mayReceive(cashier, paid));
        assertEquals(4, EventStreamController.Notice.class.getRecordComponents().length);
        assertArrayEquals(new String[] {"eventId", "type", "entityId", "entityVersion"},
                java.util.Arrays.stream(EventStreamController.Notice.class.getRecordComponents())
                        .map(java.lang.reflect.RecordComponent::getName).toArray(String[]::new));
    }

    @Test void openStreamRecipientDecisionChangesImmediatelyWithRoleAndActiveState() {
        UUID owner = user("EMPLOYEE");
        UUID technician = user("TECHNICIAN");
        UUID task = task(owner);
        EventEnvelope hint = notice("TASK_CREATED", task, owner,
                EventEnvelope.RecipientScope.ROLE, null, role("TECHNICIAN"));
        assertTrue(recipients.mayReceive(technician, hint));

        jdbc.update("DELETE FROM user_role WHERE user_id=?", technician);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",
                UUID.randomUUID(), technician, role("EMPLOYEE"));
        assertFalse(recipients.mayReceive(technician, hint));

        jdbc.update("DELETE FROM user_role WHERE user_id=?", technician);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",
                UUID.randomUUID(), technician, role("TECHNICIAN"));
        assertTrue(recipients.mayReceive(technician, hint));
        jdbc.update("UPDATE app_user SET active=false WHERE id=?", technician);
        assertFalse(recipients.mayReceive(technician, hint));
    }

    private UUID user(String role) {
        UUID id = UUID.randomUUID();
        String username = "eventit" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'اختبار بث','test',false)",
                id, username, username);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",
                UUID.randomUUID(), id, role(role));
        return id;
    }

    private UUID role(String code) {
        return jdbc.queryForObject("SELECT id FROM app_role WHERE code=?", UUID.class, code);
    }

    private UUID task(UUID owner) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO production_task(id,number_value,created_by,title) "
                + "VALUES (?,nextval('task_number_seq'),?,'اختبار بث')", id, owner);
        return id;
    }

    private UUID order(UUID owner) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO sales_order(id,number_value,created_by,pricing_mode,"
                + "discount_pct,total_before_discount,discount_amount,net_amount,vat_amount,gross_total) "
                + "VALUES (?,nextval('order_number_seq'),?,'CATALOG',0,115,0,100,15,115)", id, owner);
        return id;
    }

    private static EventEnvelope notice(String type, UUID entity, UUID owner,
            EventEnvelope.RecipientScope scope, UUID recipient, UUID role) {
        return new EventEnvelope(1, type, entity, 0, owner, scope, recipient, role, Instant.now());
    }
}

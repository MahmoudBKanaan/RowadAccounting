package com.rowad.orders;

import com.rowad.identity.SessionActor;
import com.rowad.notifications.EventEnvelope;
import com.rowad.notifications.EventRecipientPolicy;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.api.OrderCreateRequestDto;
import com.rowad.shared.api.OrderItemRequestDto;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.testing.DisposableDatabaseGuard;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

/** No test rollback: deletion, FK guards, deferred checks and row-lock races really commit. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class OrderDeleteIntegrationTests {
    private static final UUID PRINTING = UUID.fromString("00000000-0000-4000-8000-000000000001");
    @Autowired private JdbcTemplate jdbc;
    @Autowired private OrderService orders;
    @Autowired private OrderQueryService queries;
    @Autowired private EventRecipientPolicy recipients;
    @Autowired private TransactionTemplate transactions;
    private UUID creator;
    private UUID other;
    private UUID cashier;
    private UUID manager;
    private UUID item;

    @BeforeEach void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        creator = user("EMPLOYEE");
        other = user("EMPLOYEE");
        cashier = user("CASHIER");
        manager = user("SYSTEM_MANAGER");
        item = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'صنف للحذف التجريبي',?,'PRODUCT','قطعة',115.00,true)", item, PRINTING);
        actor(creator);
    }

    @AfterEach void clear() {
        SecurityContextHolder.clearContext();
        if (manager != null) jdbc.update("DELETE FROM user_role WHERE user_id=? AND role_id="
                + "'00000000-0000-4000-8100-000000000003'", manager);
    }

    @Test void deleteIsPermanentButNumberAndOriginalCreateReplayAreNotReused() {
        String key = "delete-origin-" + UUID.randomUUID();
        UUID id = orders.create(request(), key).resourceId();
        long number = jdbc.queryForObject("SELECT number_value FROM sales_order WHERE id=?",
                Long.class, id);
        assertEquals(1L, count("order_line", "order_id", id));

        orders.delete(id, 0);
        assertEquals(0L, count("sales_order", "id", id));
        assertEquals(0L, count("order_line", "order_id", id));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM domain_event WHERE "
                + "entity_id=? AND event_type='ORDER_DELETED'", Long.class, id));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM idempotency_record WHERE "
                + "resource_id=? AND state='COMPLETED'", Long.class, id));
        assertEquals(id, orders.create(request(), key).resourceId());
        assertEquals(0L, count("sales_order", "id", id));
        BusinessRuleException repeated = assertThrows(BusinessRuleException.class,
                () -> orders.delete(id, 0));
        assertEquals(404, repeated.status().value());

        UUID later = orders.create(request(), "after-delete-" + UUID.randomUUID()).resourceId();
        long laterNumber = jdbc.queryForObject("SELECT number_value FROM sales_order WHERE id=?",
                Long.class, later);
        assertTrue(laterNumber > number);
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM sales_order WHERE number_value=?",
                Long.class, number));

        long eventId = jdbc.queryForObject("SELECT event_id FROM domain_event WHERE "
                + "entity_id=? AND event_type='ORDER_DELETED'", Long.class, id);
        var event = new EventEnvelope(eventId, "ORDER_DELETED", id, 1, creator,
                EventEnvelope.RecipientScope.OWNER, null, null, Instant.now());
        assertTrue(recipients.mayReceive(creator, event));
        assertTrue(recipients.mayReceive(cashier, event));
        assertTrue(recipients.mayReceive(manager, event));
        assertFalse(recipients.mayReceive(other, event));
        jdbc.update("UPDATE app_user SET active=false WHERE id=?", creator);
        assertFalse(recipients.mayReceive(creator, event));
    }

    @Test void ownerPermissionVersionAndFinancialHistoryAreEnforced() {
        UUID id = create();
        actor(other);
        assertThrows(AccessDeniedException.class, () -> orders.delete(id, 0));
        actor(cashier);
        assertThrows(AccessDeniedException.class, () -> orders.delete(id, 0));
        actor(manager);
        assertThrows(AccessDeniedException.class, () -> orders.delete(id, 0));
        actor(creator);
        assertEquals(409, assertThrows(BusinessRuleException.class,
                () -> orders.delete(id, 9)).status().value());
        assertEquals(1L, count("sales_order", "id", id));

        issue(id);
        assertEquals(409, assertThrows(BusinessRuleException.class,
                () -> orders.delete(id, 1)).status().value());
        assertEquals(1L, count("invoice", "order_id", id));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM domain_event WHERE "
                + "entity_id=? AND event_type='ORDER_DELETED'", Long.class, id));

        UUID paid = create();
        pay(paid);
        assertEquals(409, assertThrows(BusinessRuleException.class,
                () -> orders.delete(paid, 1)).status().value());
        assertEquals(1L, count("order_payment", "order_id", paid));
        assertEquals(1L, count("receipt", "order_id", paid));
        refund(paid);
        assertEquals(409, assertThrows(BusinessRuleException.class,
                () -> orders.delete(paid, 2)).status().value());
        assertEquals(1L, count("order_refund", "order_id", paid));
    }

    @Test void editAndDeleteRaceHasExactlyOneCommittedOutcome() throws Exception {
        UUID id = create();
        UUID line = queries.detail(id).lines().getFirst().id();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<String> deletion = pool.submit(() -> {
                actor(creator); ready.countDown();
                try {
                    assertTrue(go.await(10, TimeUnit.SECONDS));
                    orders.delete(id, 0);
                    return "deleted";
                } catch (BusinessRuleException rejected) {
                    return "delete-rejected-" + rejected.status().value();
                } finally { SecurityContextHolder.clearContext(); }
            });
            Future<String> edit = pool.submit(() -> {
                actor(creator); ready.countDown();
                try {
                    assertTrue(go.await(10, TimeUnit.SECONDS));
                    orders.update(id, 0, update(line));
                    return "updated";
                } catch (BusinessRuleException rejected) {
                    return "edit-rejected-" + rejected.status().value();
                } finally { SecurityContextHolder.clearContext(); }
            });
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();
            String deleteResult = deletion.get(15, TimeUnit.SECONDS);
            String editResult = edit.get(15, TimeUnit.SECONDS);
            assertTrue(Set.of("deleted", "delete-rejected-409").contains(deleteResult), deleteResult);
            assertTrue(Set.of("updated", "edit-rejected-404").contains(editResult), editResult);
            assertTrue((deleteResult.equals("deleted") && editResult.equals("edit-rejected-404"))
                    || (deleteResult.equals("delete-rejected-409") && editResult.equals("updated")));
        }
        long remaining = count("sales_order", "id", id);
        assertEquals(remaining == 0 ? 0 : 1, count("order_line", "order_id", id));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM domain_event WHERE "
                + "entity_id=? AND event_type IN ('ORDER_UPDATED','ORDER_DELETED')",
                Long.class, id));
    }

    @Test void committedIssueAndPaymentBeatWaitingDeleteUnderSharedOrderLock() throws Exception {
        raceProtectedTransition(false);
        raceProtectedTransition(true);
    }

    private void raceProtectedTransition(boolean payment) throws Exception {
        UUID id = create();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<?> transition = pool.submit(() -> transactions.executeWithoutResult(status -> {
                jdbc.queryForObject("SELECT id FROM sales_order WHERE id=? FOR UPDATE",
                        UUID.class, id);
                locked.countDown();
                try { assertTrue(release.await(10, TimeUnit.SECONDS)); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted); }
                if (payment) payInsideTransaction(id);
                else issueInsideTransaction(id);
            }));
            assertTrue(locked.await(10, TimeUnit.SECONDS));
            Future<Integer> deletion = pool.submit(() -> {
                actor(creator);
                try { orders.delete(id, 0); return 204; }
                catch (BusinessRuleException rejected) { return rejected.status().value(); }
                finally { SecurityContextHolder.clearContext(); }
            });
            release.countDown();
            transition.get(15, TimeUnit.SECONDS);
            assertEquals(409, deletion.get(15, TimeUnit.SECONDS));
        }
        assertEquals(1L, count("sales_order", "id", id));
        assertEquals(payment ? 1L : 0L, count("order_payment", "order_id", id));
        assertEquals(payment ? 0L : 1L, count("invoice", "order_id", id));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM domain_event WHERE "
                + "entity_id=? AND event_type='ORDER_DELETED'", Long.class, id));
    }

    private UUID create() {
        return orders.create(request(), "delete-" + UUID.randomUUID()).resourceId();
    }

    private OrderCreateRequestDto request() {
        return new OrderCreateRequestDto("عميل اختبار", "0512345678", null, null,
                "CATALOG", 0, List.of(new OrderItemRequestDto(item, 0L,
                new QuantityAmount(new BigDecimal("1.000")), null, null)));
    }

    private OrderUpdateRequest update(UUID line) {
        return new OrderUpdateRequest("عميل معدل", "0512345678", null, null, "CATALOG", 0,
                List.of(new OrderUpdateRequest.Line(line, item, null,
                new QuantityAmount(new BigDecimal("2.000")), null, null, false)));
    }

    private void issue(UUID id) {
        transactions.executeWithoutResult(status -> issueInsideTransaction(id));
    }

    private void issueInsideTransaction(UUID id) {
        UUID invoice = UUID.randomUUID();
        jdbc.update("INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,"
                + "snapshot_json,snapshot_html,template_version) VALUES (?,?,"
                + "nextval('invoice_number_seq'),?,CURRENT_TIMESTAMP,"
                + "CAST('{}' AS jsonb),'لقطة اختبار','test-v1')", invoice, id, cashier);
        jdbc.update("UPDATE sales_order SET invoice_id=?,version=version+1 WHERE id=?", invoice, id);
    }

    private void pay(UUID id) {
        transactions.executeWithoutResult(status -> payInsideTransaction(id));
    }

    private void payInsideTransaction(UUID id) {
        UUID payment = UUID.randomUUID();
        jdbc.update("INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,"
                + "net_amount,vat_amount,gross_amount) VALUES (?,?,?,CURRENT_TIMESTAMP,"
                + "100.00,15.00,115.00)", payment, id, cashier);
        jdbc.update("INSERT INTO receipt(id,payment_id,order_id,number_value,issued_by,"
                + "issued_at,snapshot_json,snapshot_html,template_version) VALUES (?,?,?,"
                + "nextval('receipt_number_seq'),?,CURRENT_TIMESTAMP,CAST('{}' AS jsonb),"
                + "'لقطة اختبار','test-v1')", UUID.randomUUID(), payment, id, cashier);
        jdbc.update("UPDATE sales_order SET status='PAID',version=version+1 WHERE id=?", id);
    }

    private void refund(UUID id) {
        transactions.executeWithoutResult(status -> {
            UUID payment = jdbc.queryForObject("SELECT id FROM order_payment WHERE order_id=?",
                    UUID.class, id);
            jdbc.update("INSERT INTO order_refund(id,order_id,payment_id,confirmed_by,refunded_at,"
                    + "net_amount,vat_amount,gross_amount) VALUES (?,?,?,?,CURRENT_TIMESTAMP,"
                    + "100.00,15.00,115.00)", UUID.randomUUID(), id, payment, manager);
            jdbc.update("UPDATE sales_order SET status='REFUNDED',version=version+1 WHERE id=?", id);
        });
    }

    private UUID user(String role) {
        UUID id = UUID.randomUUID();
        String name = "delete" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'مستخدم اختبار','test',false)",
                id, name, name);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code=?", UUID.randomUUID(), id, role);
        return id;
    }

    private long count(String table, String field, UUID value) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE " + field + "=?",
                Long.class, value);
    }

    private void actor(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }
}

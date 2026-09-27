package com.rowad.orders;

import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.api.OrderCreateRequestDto;
import com.rowad.shared.api.OrderItemRequestDto;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.testing.DisposableDatabaseGuard;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

/** Concurrent committed creates and test-only SQL lifecycle races on PostgreSQL. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class OrderConcurrencyITTests {
    private static final UUID PRINTING = UUID.fromString("00000000-0000-4000-8000-000000000001");
    @Autowired private JdbcTemplate jdbc;
    @Autowired private OrderService orders;
    @Autowired private OrderQueryService queries;
    @Autowired private TransactionTemplate transactions;
    @Autowired private ObjectMapper json;
    private UUID creator;
    private UUID cashier;
    private UUID item;

    @BeforeEach void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        creator = user("EMPLOYEE");
        cashier = user("CASHIER");
        item = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'صنف تزامن',?,'PRODUCT','قطعة',115.00,true)", item, PRINTING);
        actor(creator);
    }

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test void simultaneousSuccessfulCreatesHaveDistinctCommittedNumbers() throws Exception {
        int count = 8;
        CountDownLatch ready = new CountDownLatch(count);
        CountDownLatch go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(count)) {
            var results = new java.util.ArrayList<java.util.concurrent.Future<UUID>>();
            for (int index = 0; index < count; index++) {
                results.add(pool.submit(() -> {
                    actor(creator);
                    ready.countDown();
                    try {
                        assertTrue(go.await(15, TimeUnit.SECONDS));
                        return orders.create(request(), "parallel-" + UUID.randomUUID()).resourceId();
                    } finally { SecurityContextHolder.clearContext(); }
                }));
            }
            assertTrue(ready.await(15, TimeUnit.SECONDS));
            go.countDown();
            var ids = new HashSet<UUID>();
            var numbers = new HashSet<Long>();
            for (var result : results) {
                UUID id = result.get(30, TimeUnit.SECONDS);
                assertTrue(ids.add(id));
                long number = jdbc.queryForObject("SELECT number_value FROM sales_order WHERE id=?",
                        Long.class, id);
                assertTrue(numbers.add(number));
                assertEquals(String.format("%08d", number), queries.detail(id).number().display());
                assertEquals("\"" + queries.detail(id).number().display() + "\"",
                        json.writeValueAsString(queries.detail(id).number()));
            }
            assertEquals(count, ids.size());
            assertEquals(count, jdbc.queryForObject("SELECT count(*) FROM sales_order "
                    + "WHERE created_by=?", Integer.class, creator));
        }
    }

    @Test void staleEditCannotWinAgainstIssuanceOrPaymentTransition() throws Exception {
        raceTransition(false);
        raceTransition(true);
    }

    private void raceTransition(boolean payment) throws Exception {
        UUID id = orders.create(request(), "race-" + UUID.randomUUID()).resourceId();
        UUID line = queries.detail(id).lines().getFirst().id();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch editStarted = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var transition = pool.submit(() -> transactions.executeWithoutResult(status -> {
                jdbc.queryForObject("SELECT id FROM sales_order WHERE id=? FOR UPDATE", UUID.class, id);
                locked.countDown();
                try { assertTrue(release.await(15, TimeUnit.SECONDS)); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted); }
                if (payment) payInsideTransaction(id);
                else issueInsideTransaction(id);
            }));
            assertTrue(locked.await(15, TimeUnit.SECONDS));
            var edit = pool.submit(() -> {
                actor(creator);
                editStarted.countDown();
                try {
                    orders.update(id, 0, new OrderUpdateRequest("تعديل متسابق", "0512345678", null, null,
                            "CATALOG", 0, List.of(new OrderUpdateRequest.Line(line, item,
                            null, new QuantityAmount(new BigDecimal("2.000")), null, null, false))));
                    return 200;
                } catch (BusinessRuleException rejected) {
                    return rejected.status().value();
                } finally { SecurityContextHolder.clearContext(); }
            });
            assertTrue(editStarted.await(15, TimeUnit.SECONDS));
            release.countDown();
            transition.get(30, TimeUnit.SECONDS);
            assertEquals(409, edit.get(30, TimeUnit.SECONDS));
        }
        assertEquals(1L, queries.detail(id).version());
        assertEquals("عميل تزامن", queries.detail(id).customerName());
        assertEquals(payment ? "PAID" : "PENDING_PAYMENT", queries.detail(id).status());
        assertEquals(payment ? 1L : 0L, jdbc.queryForObject(
                "SELECT count(*) FROM order_payment WHERE order_id=?", Long.class, id));
        assertEquals(payment ? 0L : 1L, jdbc.queryForObject(
                "SELECT count(*) FROM invoice WHERE order_id=?", Long.class, id));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM domain_event WHERE "
                + "entity_id=? AND event_type='ORDER_UPDATED'", Long.class, id));
    }

    private void issueInsideTransaction(UUID id) {
        UUID invoice = UUID.randomUUID();
        jdbc.update("INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,"
                + "snapshot_json,snapshot_html,template_version) VALUES (?,?,"
                + "nextval('invoice_number_seq'),?,CURRENT_TIMESTAMP,"
                + "CAST('{}' AS jsonb),'لقطة اختبار','test-v1')", invoice, id, cashier);
        jdbc.update("UPDATE sales_order SET invoice_id=?,version=version+1 WHERE id=?", invoice, id);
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

    private OrderCreateRequestDto request() {
        return new OrderCreateRequestDto("عميل تزامن", "0512345678", null, null, "CATALOG", 0,
                List.of(new OrderItemRequestDto(item, 0L,
                        new QuantityAmount(new BigDecimal("1.000")), null, null)));
    }

    private UUID user(String role) {
        UUID id = UUID.randomUUID();
        String username = "concurrency" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'مستخدم اختبار','test',false)",
                id, username, username);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code=?", UUID.randomUUID(), id, role);
        return id;
    }

    private void actor(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }
}

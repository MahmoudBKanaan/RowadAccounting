package com.rowad.payments;

import com.rowad.documents.InvoiceService;
import com.rowad.documents.DocumentQueryService;
import com.rowad.identity.SessionActor;
import com.rowad.orders.OrderService;
import com.rowad.orders.OrderUpdateRequest;
import com.rowad.operations.BusinessRuleException;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.MaintenanceService;
import com.rowad.operations.MaintenancePhase;
import com.rowad.shared.api.OrderCreateRequestDto;
import com.rowad.shared.api.OrderItemRequestDto;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.shared.commands.CommandResult;
import com.rowad.testing.DisposableDatabaseGuard;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

/** Competing real-service commands against PostgreSQL locks, unique guards and immutable rows. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class PaymentRefundConcurrencyITTests {
    private static final UUID PRINTING =
            UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String SCHEMA = "rowad_financial_races_"
            + UUID.randomUUID().toString().replace("-", "");

    @DynamicPropertySource
    static void isolatedDisposableSchema(DynamicPropertyRegistry registry) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        String baseUrl = System.getenv("ROWAD_DB_URL");
        try (Connection admin = DriverManager.getConnection(baseUrl,
                System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
             Statement sql = admin.createStatement()) {
            sql.execute("CREATE SCHEMA " + SCHEMA);
            sql.execute("GRANT USAGE ON SCHEMA " + SCHEMA + " TO rowad_runtime");
        }
        String isolatedUrl = baseUrl + "?currentSchema=" + SCHEMA;
        registry.add("spring.datasource.url", () -> isolatedUrl);
        registry.add("spring.flyway.url", () -> isolatedUrl);
        registry.add("spring.flyway.schemas", () -> SCHEMA);
        registry.add("spring.flyway.default-schema", () -> SCHEMA);
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private OrderService orders;
    @Autowired private InvoiceService invoices;
    @Autowired private DocumentQueryService documents;
    @Autowired private PaymentService payments;
    @Autowired private RefundService refunds;
    @Autowired private ObjectMapper json;
    @Autowired private BusinessMutationInterceptor barrier;
    @Autowired private MaintenanceService maintenance;
    @Autowired private PlatformTransactionManager transactionManager;
    private UUID creator;
    private UUID otherEmployee;
    private UUID cashier;
    private UUID secondCashier;
    private UUID manager;
    private UUID secondManager;
    private UUID managerEmployee;
    private UUID managerCashier;
    private UUID technician;
    private UUID copiedGrant;
    private UUID item;

    @BeforeEach void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        creator = user("EMPLOYEE");
        otherEmployee = user("EMPLOYEE");
        cashier = user("CASHIER");
        secondCashier = user("CASHIER");
        manager = user("SYSTEM_MANAGER");
        secondManager = manager; // Separate concurrent session, same sole administrator.
        managerEmployee = user("EMPLOYEE");
        managerCashier = user("CASHIER");
        technician = user("TECHNICIAN");
        copiedGrant = copiedGrantUser();
        item = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'صنف سباق مالي',?,'PRODUCT','قطعة',115.00,true)", item, PRINTING);
    }

    @AfterEach void clearActor() {
        SecurityContextHolder.clearContext();
        if (manager != null) jdbc.update("DELETE FROM user_role WHERE user_id=? AND role_id="
                + "'00000000-0000-4000-8100-000000000003'", manager);
    }

    @Test void twoIndependentCashiersAndManagersCannotDoubleRecord() throws Exception {
        UUID order = newOrder();
        ResultPair paymentRace = race(
                () -> as(cashier, () -> payments.confirm(order, key())),
                () -> as(secondCashier, () -> payments.confirm(order, key())));
        assertOneSuccessOneConflict(paymentRace, "PAYMENT_ORDER_STATE");
        assertFinancialCounts(order, 1, 1, 0, 1, 0);
        UUID paymentId = jdbc.queryForObject("SELECT id FROM order_payment WHERE order_id=?",
                UUID.class, order);
        UUID receiptId = jdbc.queryForObject("SELECT id FROM receipt WHERE order_id=?",
                UUID.class, order);
        assertNotNull(paymentId);
        assertNotNull(receiptId);

        ResultPair refundRace = race(
                () -> as(manager, () -> refunds.confirm(order, null, key())),
                () -> as(secondManager, () -> refunds.confirm(order, null, key())));
        assertOneSuccessOneConflict(refundRace, "REFUND_ORDER_STATE");
        assertFinancialCounts(order, 1, 1, 1, 1, 1);
        assertEquals(paymentId, jdbc.queryForObject(
                "SELECT payment_id FROM order_refund WHERE order_id=?", UUID.class, order));
        assertEquals("REFUNDED", status(order));
    }

    @Test void maintenanceRequestDrainsAnAdmittedRealPaymentAndRejectsNextFinancialWrite()
            throws Exception {
        UUID order = newOrder();
        CountDownLatch admitted = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        CountDownLatch preparingStarted = new CountDownLatch(1);
        UUID token = null;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var payment = pool.submit(() -> as(cashier, () ->
                    new TransactionTemplate(transactionManager).execute(status -> {
                        barrier.admit();
                        admitted.countDown();
                        try { assertTrue(proceed.await(10, TimeUnit.SECONDS)); }
                        catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(interrupted);
                        }
                        return payments.confirm(order, key());
                    })));
            try {
                assertTrue(admitted.await(10, TimeUnit.SECONDS));
                var preparing = pool.submit(() -> {
                    preparingStarted.countDown();
                    return maintenance.prepare("financial-race-test");
                });
                assertTrue(preparingStarted.await(10, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class,
                        () -> preparing.get(250, TimeUnit.MILLISECONDS));
                proceed.countDown();
                assertEquals(200, payment.get(15, TimeUnit.SECONDS).statusCode());
                token = preparing.get(15, TimeUnit.SECONDS);
                assertEquals(MaintenancePhase.QUIESCED, maintenance.quiesce(token).phase());
                assertFinancialCounts(order, 1, 1, 0, 1, 0);
                BusinessRuleException denied = assertThrows(BusinessRuleException.class,
                        () -> as(manager, () -> refunds.confirm(order, null, key())));
                assertEquals("LOCAL_MAINTENANCE", denied.code());
                assertFinancialCounts(order, 1, 1, 0, 1, 0);
            } finally {
                proceed.countDown();
                if (token != null) maintenance.release(token, true);
                else if (maintenance.status().blocked())
                    maintenance.controlledRecovery(true, "TEST_FIXTURE_CLEANUP");
            }
        }
    }

    @Test void lostResponsesAcrossSeparateAuthenticatedThreadsReplayOnlyOriginalEffects()
            throws Exception {
        UUID order = newOrder();
        String paymentKey = key();
        CommandResult firstPayment = as(cashier, () -> payments.confirm(order, paymentKey));
        // The caller loses this response; another session for the same actor reconciles it.
        CommandResult replayPayment = race(
                () -> as(cashier, () -> payments.confirm(order, paymentKey)),
                () -> as(cashier, () -> payments.confirm(order, paymentKey)))
                .matchingResults();
        assertEquals(firstPayment, replayPayment);
        String refundKey = key();
        CommandResult firstRefund = as(manager,
                () -> refunds.confirm(order, "سبب محفوظ", refundKey));
        CommandResult replayRefund = race(
                () -> as(manager, () -> refunds.confirm(order, "سبب محفوظ", refundKey)),
                () -> as(manager, () -> refunds.confirm(order, "سبب محفوظ", refundKey)))
                .matchingResults();
        assertEquals(firstRefund, replayRefund);
        BusinessRuleException changed = assertThrows(BusinessRuleException.class,
                () -> as(manager, () -> refunds.confirm(order, "سبب مختلف", refundKey)));
        assertEquals("IDEMPOTENCY_KEY_REUSED", changed.code());
        assertFinancialCounts(order, 1, 1, 1, 1, 1);
    }

    @RepeatedTest(5) void invoiceAndPaymentRaceSerializesAndReceiptKeepsItsOriginalReference()
            throws Exception {
        UUID order = newOrder();
        ResultPair outcomes = race(
                () -> as(managerCashier, () -> invoices.issue(order, key())),
                () -> as(cashier, () -> payments.confirm(order, key())));
        if (outcomes.first() instanceof Throwable failure) {
            assertInstanceOf(BusinessRuleException.class, failure);
            assertEquals("INVOICE_ORDER_STATE", ((BusinessRuleException) failure).code());
        }
        if (outcomes.second() instanceof Throwable failure) fail("Payment lost the race", failure);
        assertInstanceOf(CommandResult.class, outcomes.second());
        UUID invoiceId = jdbc.query("SELECT id FROM invoice WHERE order_id=?",
                (row, index) -> row.getObject(1, UUID.class), order).stream()
                .findFirst().orElse(null);
        assertEquals(invoiceId != null, outcomes.first() instanceof CommandResult);
        UUID receiptId = jdbc.queryForObject("SELECT id FROM receipt WHERE order_id=?",
                UUID.class, order);
        assertEquals("PAID", status(order));
        assertFinancialCounts(order, 1, 1, 0, 1, 0);
        assertEquals(invoiceId == null ? 0L : 1L, count("invoice", order));
        UUID reference = jdbc.queryForObject("SELECT invoice_id FROM receipt WHERE id=?",
                UUID.class, receiptId);
        assertTrue(reference == null || reference.equals(invoiceId));
        String snapshot = jdbc.queryForObject("SELECT snapshot_json::text FROM receipt WHERE id=?",
                String.class, receiptId);
        JsonNode referenceAtPayment = json.readTree(snapshot).get("invoiceIdAtPayment");
        assertEquals(reference == null ? null : reference.toString(),
                referenceAtPayment.isNull() ? null : referenceAtPayment.asText());
        assertEquals(invoiceId == null ? 1L : 2L, jdbc.queryForObject("SELECT version FROM sales_order WHERE id=?",
                Long.class, order));
        UUID rewrittenReference = reference == null ? UUID.randomUUID() : null;
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "UPDATE receipt SET invoice_id=? WHERE id=?", rewrittenReference, receiptId));
        assertEquals(snapshot, jdbc.queryForObject(
                "SELECT snapshot_json::text FROM receipt WHERE id=?", String.class, receiptId));
    }

    @RepeatedTest(5) void paymentAndRefundRaceNeverObservesPaidWithoutItsPayment()
            throws Exception {
        UUID order = newOrder();
        ResultPair outcomes = race(
                () -> as(cashier, () -> payments.confirm(order, key())),
                () -> as(manager, () -> refunds.confirm(order, null, key())));
        if (outcomes.first() instanceof Throwable failure) fail("Payment lost the race", failure);
        assertInstanceOf(CommandResult.class, outcomes.first());
        if (outcomes.second() instanceof Throwable failure) {
            assertInstanceOf(BusinessRuleException.class, failure);
            assertEquals("REFUND_ORDER_STATE", ((BusinessRuleException) failure).code());
            assertEquals("PAID", status(order));
            as(manager, () -> refunds.confirm(order, null, key()));
        }
        assertEquals("REFUNDED", status(order));
        assertFinancialCounts(order, 1, 1, 1, 1, 1);
    }

    @Test void editAndDeleteCompetingWithPaymentNeverRewritePaidContent() throws Exception {
        UUID editable = newOrder();
        ResultPair edit = race(
                () -> as(creator, () -> orders.update(editable, 0,
                        update(editable, "اسم بعد التعديل"))),
                () -> as(cashier, () -> payments.confirm(editable, key())));
        if (edit.second() instanceof Throwable failure) {
            fail("Payment lost the edit/payment race; edit outcome=" + edit.first(), failure);
        }
        assertInstanceOf(CommandResult.class, edit.second());
        assertEquals("PAID", status(editable));
        assertFinancialCounts(editable, 1, 1, 0, 1, 0);
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM order_payment p "
                + "JOIN sales_order o ON o.id=p.order_id WHERE o.id=? "
                + "AND p.net_amount=o.net_amount AND p.vat_amount=o.vat_amount "
                + "AND p.gross_amount=o.gross_total", Long.class, editable));
        assertThrows(RuntimeException.class,
                () -> as(creator, () -> orders.update(editable,
                        version(editable), update(editable, "ممنوع بعد السداد"))));

        UUID deletable = newOrder();
        ResultPair deletion = race(
                () -> as(creator, () -> { orders.delete(deletable, 0); return "deleted"; }),
                () -> as(secondCashier, () -> payments.confirm(deletable, key())));
        boolean exists = jdbc.queryForObject("SELECT count(*) FROM sales_order WHERE id=?",
                Long.class, deletable) == 1;
        if (exists) {
            assertEquals("PAID", status(deletable));
            assertFinancialCounts(deletable, 1, 1, 0, 1, 0);
            assertInstanceOf(CommandResult.class, deletion.second());
        } else {
            assertEquals("deleted", deletion.first());
            assertEquals(0L, count("order_payment", deletable));
            assertEquals(0L, count("receipt", deletable));
        }
    }

    @Test void protectedMembershipAndFrozenHistorySurviveRefund() {
        UUID order = newOrder();
        UUID otherOrder = newOrder();
        UUID invoiceId = as(managerCashier, () -> invoices.issue(order, key())).resourceId();
        as(cashier, () -> payments.confirm(order, key()));
        UUID receiptId = jdbc.queryForObject("SELECT id FROM receipt WHERE order_id=?",
                UUID.class, order);
        byte[] invoicePdf = "%PDF-1.4 frozen invoice".getBytes(StandardCharsets.US_ASCII);
        byte[] receiptPdf = "%PDF-1.4 frozen receipt".getBytes(StandardCharsets.US_ASCII);
        jdbc.update("UPDATE invoice SET pdf_bytes=?,pdf_sha256=encode(sha256(?),'hex'),"
                + "render_state='READY',rendered_at=CURRENT_TIMESTAMP WHERE id=?",
                invoicePdf, invoicePdf, invoiceId);
        jdbc.update("UPDATE receipt SET pdf_bytes=?,pdf_sha256=encode(sha256(?),'hex'),"
                + "render_state='READY',rendered_at=CURRENT_TIMESTAMP WHERE id=?",
                receiptPdf, receiptPdf, receiptId);
        String invoiceHtml = jdbc.queryForObject("SELECT snapshot_html FROM invoice WHERE id=?",
                String.class, invoiceId);
        String receiptHtml = jdbc.queryForObject("SELECT snapshot_html FROM receipt WHERE id=?",
                String.class, receiptId);
        String savedLine = jdbc.queryForObject("SELECT name_snapshot || ':' || "
                + "gross_after_discount::text FROM order_line WHERE order_id=?",
                String.class, order);
        jdbc.update("UPDATE catalog_item SET name_ar='صنف مختلف',gross_price=230.00,"
                + "version=version+1 WHERE id=?", item);
        jdbc.update("UPDATE company_settings SET legal_name='شركة مختلفة',"
                + "version=version+1 WHERE id=1");
        jdbc.update("UPDATE app_user SET display_name='ممثل تغير' WHERE id=?", creator);

        for (UUID nonManager : List.of(creator, technician, copiedGrant)) {
            assertThrows(AccessDeniedException.class, () -> as(nonManager,
                    () -> refunds.confirm(order, null, key())));
        }
        assertThrows(AccessDeniedException.class, () -> as(managerEmployee,
                () -> orders.update(otherOrder, 0, update(otherOrder, "مدير ليس المنشئ"))));
        assertThrows(AccessDeniedException.class, () -> as(managerEmployee,
                () -> refunds.confirm(order, "محاولة بلا دور المدير", key())));
        as(manager, () -> refunds.confirm(order, "خطأ تشغيلي مصحح خارج النظام", key()));
        assertEquals("REFUNDED", status(order));
        assertFinancialCounts(order, 1, 1, 1, 1, 1);
        assertThrows(RuntimeException.class,
                () -> as(creator, () -> { orders.delete(order, version(order)); return null; }));
        assertThrows(RuntimeException.class,
                () -> as(creator, () -> orders.update(order, version(order),
                        update(order, "ممنوع"))));
        assertThrows(BusinessRuleException.class,
                () -> as(cashier, () -> payments.confirm(order, key())));
        assertThrows(BusinessRuleException.class,
                () -> as(manager, () -> refunds.confirm(order, null, key())));
        assertEquals(invoiceHtml, jdbc.queryForObject("SELECT snapshot_html FROM invoice WHERE id=?",
                String.class, invoiceId));
        assertEquals(receiptHtml, jdbc.queryForObject("SELECT snapshot_html FROM receipt WHERE id=?",
                String.class, receiptId));
        assertEquals(savedLine, jdbc.queryForObject("SELECT name_snapshot || ':' || "
                + "gross_after_discount::text FROM order_line WHERE order_id=?",
                String.class, order));
        assertArrayEquals(invoicePdf, jdbc.queryForObject("SELECT pdf_bytes FROM invoice WHERE id=?",
                byte[].class, invoiceId));
        assertArrayEquals(receiptPdf, jdbc.queryForObject("SELECT pdf_bytes FROM receipt WHERE id=?",
                byte[].class, receiptId));
        assertArrayEquals(invoicePdf, as(creator, () -> documents.invoice(invoiceId).bytes()));
        assertArrayEquals(receiptPdf, as(creator, () -> documents.receipt(receiptId).bytes()));
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "UPDATE invoice SET snapshot_html='rewritten' WHERE id=?", invoiceId));
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "UPDATE receipt SET snapshot_html='rewritten' WHERE id=?", receiptId));
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "UPDATE order_payment SET gross_amount=1 WHERE order_id=?", order));
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "UPDATE order_refund SET gross_amount=1 WHERE order_id=?", order));

        UUID paidWithoutInvoice = newOrder();
        as(cashier, () -> payments.confirm(paidWithoutInvoice, key()));
        as(manager, () -> refunds.confirm(paidWithoutInvoice, null, key()));
        assertThrows(BusinessRuleException.class,
                () -> as(managerCashier, () -> invoices.issue(paidWithoutInvoice, key())));
        assertEquals(0L, count("invoice", paidWithoutInvoice));
    }

    private ResultPair race(Supplier<Object> first, Supplier<Object> second) throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { gate.await(); return attempt(first); });
            var b = pool.submit(() -> { gate.await(); return attempt(second); });
            gate.countDown();
            return new ResultPair(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS));
        }
    }

    private Object attempt(Supplier<Object> action) {
        try { return action.get(); }
        catch (RuntimeException failure) { return failure; }
        finally { SecurityContextHolder.clearContext(); }
    }

    private record ResultPair(Object first, Object second) {
        CommandResult matchingResults() {
            assertInstanceOf(CommandResult.class, first);
            assertEquals(first, second);
            return (CommandResult) first;
        }
    }

    private void assertOneSuccessOneConflict(ResultPair pair, String code) {
        assertEquals(1, List.of(pair.first(), pair.second()).stream()
                .filter(CommandResult.class::isInstance).count());
        Object loser = pair.first() instanceof CommandResult ? pair.second() : pair.first();
        assertInstanceOf(BusinessRuleException.class, loser);
        assertEquals(code, ((BusinessRuleException) loser).code());
    }

    private OrderUpdateRequest update(UUID order, String name) {
        UUID line = jdbc.queryForObject("SELECT id FROM order_line WHERE order_id=?",
                UUID.class, order);
        return new OrderUpdateRequest(name, "0512345678", null, null, "CATALOG", 0,
                List.of(new OrderUpdateRequest.Line(line, item, null,
                        new QuantityAmount(new BigDecimal("1.000")), null, null, false)));
    }

    private UUID newOrder() {
        long catalogVersion = jdbc.queryForObject("SELECT version FROM catalog_item WHERE id=?",
                Long.class, item);
        return as(creator, () -> orders.create(new OrderCreateRequestDto("عميل تنافس مالي", "0512345678", null,
                null, "CATALOG", 0, List.of(new OrderItemRequestDto(item, catalogVersion,
                        new QuantityAmount(new BigDecimal("1.000")), null, null))), key()))
                .resourceId();
    }

    private UUID user(String... roles) {
        UUID id = UUID.randomUUID();
        String username = "race" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,?, 'test',false)",
                id, username, username, "ممثل سباق مالي");
        for (String role : roles) jdbc.update("INSERT INTO user_role(id,user_id,role_id) "
                + "SELECT ?,?,id FROM app_role WHERE code=?", UUID.randomUUID(), id, role);
        return id;
    }

    private UUID copiedGrantUser() {
        UUID role = UUID.randomUUID();
        jdbc.update("INSERT INTO app_role(id,code,name_ar,protected) VALUES (?,?,?,false)",
                role, "RACE_COPY_" + role.toString().substring(0, 8).toUpperCase(),
                "دور غير محمي");
        jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) "
                + "VALUES (?,?,'refunds.confirm')", UUID.randomUUID(), role);
        UUID user = user("EMPLOYEE");
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",
                UUID.randomUUID(), user, role);
        return user;
    }

    private <T> T as(UUID id, Supplier<T> action) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
        return action.get();
    }

    private long count(String table, UUID order) {
        if (!List.of("order_payment", "receipt", "order_refund", "invoice")
                .contains(table)) throw new IllegalArgumentException();
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE order_id=?",
                Long.class, order);
    }

    private void assertFinancialCounts(UUID order, long payment, long receipt, long refund,
            long paidEvents, long refundEvents) {
        assertEquals(payment, count("order_payment", order));
        assertEquals(receipt, count("receipt", order));
        assertEquals(refund, count("order_refund", order));
        assertEquals(paidEvents, jdbc.queryForObject("SELECT count(*) FROM domain_event "
                + "WHERE entity_id=? AND event_type='ORDER_PAID'", Long.class, order));
        assertEquals(refundEvents, jdbc.queryForObject("SELECT count(*) FROM domain_event "
                + "WHERE entity_id=? AND event_type='ORDER_REFUNDED'", Long.class, order));
    }

    private String status(UUID order) {
        return jdbc.queryForObject("SELECT status FROM sales_order WHERE id=?", String.class, order);
    }

    private long version(UUID order) {
        return jdbc.queryForObject("SELECT version FROM sales_order WHERE id=?", Long.class, order);
    }

    private String key() { return "financial-race-" + UUID.randomUUID(); }
}

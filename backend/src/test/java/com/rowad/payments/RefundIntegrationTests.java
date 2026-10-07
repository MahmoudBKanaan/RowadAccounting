package com.rowad.payments;

import com.rowad.documents.InvoiceService;
import com.rowad.documents.DocumentQueryService;
import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.orders.OrderService;
import com.rowad.orders.OrderQueryService;
import com.rowad.shared.api.OrderCreateRequestDto;
import com.rowad.shared.api.OrderItemRequestDto;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.commands.CommandResult;
import com.rowad.shared.validation.ApiInputException;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

/** Protected-manager full refund behavior against real PostgreSQL constraints. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class RefundIntegrationTests {
    private static final UUID PRINTING =
            UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String SCHEMA = "rowad_refund_fixture_"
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
    @Autowired private PaymentService payments;
    @Autowired private RefundService refunds;
    @Autowired private OrderQueryService queries;
    @Autowired private DocumentQueryService documents;
    @Autowired private ObjectMapper json;
    private UUID creator;
    private UUID cashier;
    private UUID manager;
    private UUID copiedGrantNonManager;
    private UUID item;

    @BeforeEach void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        creator = user("EMPLOYEE", "منشئ اختبار الاسترداد");
        cashier = user("CASHIER", "أمين اختبار الاسترداد");
        manager = user("SYSTEM_MANAGER", "مدير اختبار الاسترداد");
        copiedGrantNonManager = copiedRefundGrantUser();
        item = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'صنف استرداد اختباري',?,'PRODUCT','قطعة',115.00,true)",
                item, PRINTING);
    }

    @AfterEach void clearActor() {
        SecurityContextHolder.clearContext();
        if (manager != null) jdbc.update("DELETE FROM user_role WHERE user_id=? AND role_id="
                + "'00000000-0000-4000-8100-000000000003'", manager);
    }

    @Test void managerRecordsOneExactFullRefundAndPreservesAllHistory() {
        PaidFixture paid = paidOrder(true);
        byte[] invoicePdf = "%PDF-1.4 invoice chronology".getBytes(StandardCharsets.US_ASCII);
        byte[] receiptPdf = "%PDF-1.4 receipt chronology".getBytes(StandardCharsets.US_ASCII);
        jdbc.update("UPDATE invoice SET pdf_bytes=?,pdf_sha256=encode(sha256(?), 'hex'),"
                + "render_state='READY',rendered_at=CURRENT_TIMESTAMP WHERE id=?",
                invoicePdf, invoicePdf, paid.invoiceId());
        jdbc.update("UPDATE receipt SET pdf_bytes=?,pdf_sha256=encode(sha256(?), 'hex'),"
                + "render_state='READY',rendered_at=CURRENT_TIMESTAMP WHERE id=?",
                receiptPdf, receiptPdf, paid.receiptId());
        actor(manager);
        String key = "refund-" + UUID.randomUUID();
        CommandResult first = refunds.confirm(paid.orderId(), "  سبب اختباري  ", key);
        CommandResult replay = refunds.confirm(paid.orderId(), "سبب اختباري", key);

        assertEquals(first, replay);
        assertEquals(200, first.statusCode());
        JsonNode body = json.readTree(first.bodyJson());
        UUID refundId = UUID.fromString(body.get("id").asText());
        assertEquals(paid.orderId().toString(), body.get("orderId").asText());
        assertEquals(paid.paymentId().toString(), body.get("paymentId").asText());
        assertEquals(manager.toString(), body.get("confirmedBy").asText());
        assertEquals("سبب اختباري", body.get("note").asText());
        assertEquals("100.00", body.get("netAmount").asText());
        assertEquals("15.00", body.get("vatAmount").asText());
        assertEquals("115.00", body.get("grossAmount").asText());
        assertEquals(3L, body.get("orderVersion").asLong());

        assertEquals("REFUNDED", jdbc.queryForObject(
                "SELECT status FROM sales_order WHERE id=?", String.class, paid.orderId()));
        assertEquals(1L, count("order_refund", "order_id", paid.orderId()));
        assertEquals(1L, count("order_payment", "order_id", paid.orderId()));
        assertEquals(1L, count("invoice", "order_id", paid.orderId()));
        assertEquals(1L, count("receipt", "order_id", paid.orderId()));
        assertEquals(paid.invoiceId(), jdbc.queryForObject(
                "SELECT invoice_id FROM sales_order WHERE id=?", UUID.class, paid.orderId()));
        assertEquals(paid.paymentId(), jdbc.queryForObject(
                "SELECT payment_id FROM order_refund WHERE id=?", UUID.class, refundId));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM order_refund r "
                + "JOIN order_payment p ON p.id=r.payment_id "
                + "WHERE r.id=? AND r.net_amount=p.net_amount "
                + "AND r.vat_amount=p.vat_amount AND r.gross_amount=p.gross_amount",
                Long.class, refundId));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM domain_event "
                + "WHERE event_type='ORDER_REFUNDED' AND entity_id=? AND entity_version=3",
                Long.class, paid.orderId()));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM idempotency_record "
                + "WHERE resource_id=? AND operation='refunds.confirm' AND state='COMPLETED'",
                Long.class, refundId));

        actor(creator);
        OrderQueryService.Detail detail = queries.detail(paid.orderId());
        assertEquals("REFUNDED", detail.status());
        assertEquals(paid.invoiceId(), detail.invoice().id());
        assertEquals(paid.paymentId(), detail.payment().id());
        assertEquals(paid.receiptId(), detail.payment().receiptId());
        assertEquals(refundId, detail.refund().id());
        assertEquals(manager, detail.refund().confirmedBy());
        assertEquals("مدير اختبار الاسترداد", detail.refund().confirmedByName());
        assertEquals("سبب اختباري", detail.refund().note());
        assertArrayEquals(invoicePdf, documents.invoice(paid.invoiceId()).bytes());
        assertArrayEquals(receiptPdf, documents.receipt(paid.receiptId()).bytes());
    }

    @Test void fullyPaidInstallmentsRefundTheTotalCollectedAcrossAllPayments() {
        UUID orderId = newOrder();
        actor(cashier);
        payments.confirm(orderId, new MoneyAmount(new BigDecimal("30.00")),
                "refund-part-1-" + UUID.randomUUID());
        payments.confirm(orderId, new MoneyAmount(new BigDecimal("85.00")),
                "refund-part-2-" + UUID.randomUUID());
        actor(manager);
        JsonNode result = json.readTree(refunds.confirm(orderId,
                "استرداد طلب مكتمل", "refund-installments-" + UUID.randomUUID()).bodyJson());
        assertEquals("115.00", result.get("grossAmount").asText());
        assertEquals("100.00", result.get("netAmount").asText());
        assertEquals("15.00", result.get("vatAmount").asText());
        assertEquals(2L, count("order_payment", "order_id", orderId));
        assertEquals(1L, count("order_refund", "order_id", orderId));
        assertEquals("REFUNDED", jdbc.queryForObject(
                "SELECT status FROM sales_order WHERE id=?", String.class, orderId));
    }

    @Test void protectedMembershipStateAndSecondEffectAreAllEnforced() {
        UUID pending = newOrder();
        actor(manager);
        BusinessRuleException pendingFailure = assertThrows(BusinessRuleException.class,
                () -> refunds.confirm(pending, null, "pending-" + UUID.randomUUID()));
        assertEquals("REFUND_ORDER_STATE", pendingFailure.code());

        PaidFixture paid = paidOrder(false);
        actor(cashier);
        assertThrows(AccessDeniedException.class, () -> refunds.confirm(paid.orderId(),
                null, "cashier-refund-" + UUID.randomUUID()));
        actor(copiedGrantNonManager);
        assertThrows(AccessDeniedException.class, () -> refunds.confirm(paid.orderId(),
                null, "copied-grant-" + UUID.randomUUID()));

        actor(manager);
        refunds.confirm(paid.orderId(), null, "first-refund-" + UUID.randomUUID());
        BusinessRuleException second = assertThrows(BusinessRuleException.class,
                () -> refunds.confirm(paid.orderId(), null,
                        "second-refund-" + UUID.randomUUID()));
        assertEquals("REFUND_ORDER_STATE", second.code());
        assertEquals(1L, count("order_refund", "order_id", paid.orderId()));
    }

    @Test void changingPayloadUnderOneKeyIsAnIdempotencyConflict() {
        PaidFixture paid = paidOrder(false);
        actor(manager);
        String key = "refund-note-" + UUID.randomUUID();
        refunds.confirm(paid.orderId(), "الأول", key);
        BusinessRuleException changed = assertThrows(BusinessRuleException.class,
                () -> refunds.confirm(paid.orderId(), "الثاني", key));
        assertEquals("IDEMPOTENCY_KEY_REUSED", changed.code());
        assertEquals(1L, count("order_refund", "order_id", paid.orderId()));
    }

    @Test void noteValidationRunsAtTheServiceBoundary() {
        PaidFixture paid = paidOrder(false);
        actor(manager);
        ApiInputException unsafe = assertThrows(ApiInputException.class,
                () -> refunds.confirm(paid.orderId(), "bad\u202etext",
                        "unsafe-note-" + UUID.randomUUID()));
        assertEquals("INVALID_REFUND_NOTE", unsafe.code());
        assertEquals(0L, count("order_refund", "order_id", paid.orderId()));
    }

    @Test void simultaneousManagerClicksWithOneKeyCreateOneRefund() throws Exception {
        PaidFixture paid = paidOrder(false);
        String key = "same-refund-click-" + UUID.randomUUID();
        CountDownLatch gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> confirmAsManager(paid.orderId(), key, gate));
            var second = pool.submit(() -> confirmAsManager(paid.orderId(), key, gate));
            gate.countDown();
            assertEquals(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));
        }
        assertEquals(1L, count("order_refund", "order_id", paid.orderId()));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM domain_event "
                + "WHERE event_type='ORDER_REFUNDED' AND entity_id=?",
                Long.class, paid.orderId()));
    }

    @Test void lateEventFailureRollsBackRefundStateEventAndCommandResult() throws Exception {
        PaidFixture paid = paidOrder(false);
        String key = "refund-late-failure-" + UUID.randomUUID();
        migrationSql("CREATE FUNCTION reject_test_refund_event() RETURNS TRIGGER "
                + "LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test late failure'; END $$; "
                + "CREATE TRIGGER reject_test_refund_event BEFORE INSERT ON domain_event "
                + "FOR EACH ROW WHEN (NEW.event_type='ORDER_REFUNDED') "
                + "EXECUTE FUNCTION reject_test_refund_event()");
        try {
            actor(manager);
            assertThrows(DataAccessException.class,
                    () -> refunds.confirm(paid.orderId(), null, key));
            assertEquals("PAID", jdbc.queryForObject(
                    "SELECT status FROM sales_order WHERE id=?", String.class, paid.orderId()));
            assertEquals(0L, count("order_refund", "order_id", paid.orderId()));
            assertEquals(1L, count("order_payment", "order_id", paid.orderId()));
            assertEquals(1L, count("receipt", "order_id", paid.orderId()));
            assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM idempotency_record "
                    + "WHERE operation='refunds.confirm' AND idempotency_key=?",
                    Long.class, key));
        } finally {
            migrationSql("DROP TRIGGER IF EXISTS reject_test_refund_event ON domain_event; "
                    + "DROP FUNCTION IF EXISTS reject_test_refund_event()");
        }
    }

    private CommandResult confirmAsManager(UUID orderId, String key, CountDownLatch gate)
            throws Exception {
        actor(manager);
        try {
            assertTrue(gate.await(10, TimeUnit.SECONDS));
            return refunds.confirm(orderId, null, key);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private PaidFixture paidOrder(boolean withInvoice) {
        UUID orderId = newOrder();
        actor(cashier);
        UUID invoiceId = withInvoice ? invoices.issue(orderId,
                "refund-invoice-" + UUID.randomUUID()).resourceId() : null;
        CommandResult payment = payments.confirm(orderId,
                "refund-payment-" + UUID.randomUUID());
        UUID receiptId = UUID.fromString(json.readTree(payment.bodyJson())
                .get("receiptId").asText());
        return new PaidFixture(orderId, payment.resourceId(), receiptId, invoiceId);
    }

    private UUID newOrder() {
        actor(creator);
        return orders.create(new OrderCreateRequestDto("عميل استرداد", "0512345678", null, null,
                "CATALOG", 0, List.of(new OrderItemRequestDto(item, 0L,
                new QuantityAmount(new BigDecimal("1.000")), null, null))),
                "order-for-refund-" + UUID.randomUUID()).resourceId();
    }

    private UUID user(String role, String displayName) {
        UUID id = UUID.randomUUID();
        String username = "refund" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,?, 'test',false)",
                id, username, username, displayName);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code=?", UUID.randomUUID(), id, role);
        return id;
    }

    private UUID copiedRefundGrantUser() {
        UUID roleId = UUID.randomUUID();
        String code = "REFUND_COPY_" + roleId.toString().replace("-", "").substring(0, 12)
                .toUpperCase(java.util.Locale.ROOT);
        jdbc.update("INSERT INTO app_role(id,code,name_ar,protected) VALUES (?,?,'نسخة استرداد',false)",
                roleId, code);
        jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) "
                + "VALUES (?,?, 'refunds.confirm')", UUID.randomUUID(), roleId);
        UUID userId = UUID.randomUUID();
        String username = "refundcopy" + userId.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'غير مدير بصلاحية منسوخة','test',false)",
                userId, username, username);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",
                UUID.randomUUID(), userId, roleId);
        return userId;
    }

    private void actor(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }

    private long count(String table, String column, UUID id) {
        if (!List.of("order_refund", "order_payment", "receipt", "invoice").contains(table)
                || !"order_id".equals(column)) throw new IllegalArgumentException();
        Long value = jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE "
                + column + "=?", Long.class, id);
        return value == null ? 0 : value;
    }

    private void migrationSql(String statement) throws Exception {
        String url = System.getenv("ROWAD_DB_URL") + "?currentSchema=" + SCHEMA;
        try (Connection migration = DriverManager.getConnection(url,
                System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
             Statement sql = migration.createStatement()) {
            sql.execute(statement);
        }
    }

    private record PaidFixture(UUID orderId, UUID paymentId, UUID receiptId, UUID invoiceId) {}
}

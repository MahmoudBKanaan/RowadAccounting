package com.rowad.payments;

import com.rowad.documents.InvoiceService;
import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.orders.OrderService;
import com.rowad.orders.OrderQueryService;
import com.rowad.shared.api.OrderCreateRequestDto;
import com.rowad.shared.api.OrderItemRequestDto;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.shared.commands.CommandResult;
import com.rowad.testing.DisposableDatabaseGuard;
import java.math.BigDecimal;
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

/** Whole-order payment, receipt, job, event and idempotency commit as one PostgreSQL unit. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class PaymentIntegrationTests {
    private static final UUID PRINTING =
            UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String SCHEMA = "rowad_payment_fixture_"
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
    @Autowired private OrderQueryService queries;
    @Autowired private ObjectMapper json;
    private UUID creator;
    private UUID cashier;
    private UUID manager;
    private UUID item;

    @BeforeEach void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        creator = user("EMPLOYEE", "منشئ اختبار السداد");
        cashier = user("CASHIER", "أمين اختبار السداد");
        manager = user("SYSTEM_MANAGER", "مدير دون دور أمين");
        item = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'صنف سداد اختباري',?,'PRODUCT','قطعة',115.00,true)",
                item, PRINTING);
    }

    @AfterEach void clearActor() { SecurityContextHolder.clearContext(); }

    @Test void confirmsSavedWholeAmountAndCreatesOneReceiptJobEventAtomically() {
        UUID orderId = newOrder();
        actor(cashier);
        String key = "payment-" + UUID.randomUUID();
        CommandResult first = payments.confirm(orderId, key);
        CommandResult replay = payments.confirm(orderId, key);

        assertEquals(first, replay);
        assertEquals(200, first.statusCode());
        JsonNode response = json.readTree(first.bodyJson());
        UUID paymentId = UUID.fromString(response.get("id").asText());
        UUID receiptId = UUID.fromString(response.get("receiptId").asText());
        assertEquals(orderId.toString(), response.get("orderId").asText());
        assertEquals(cashier.toString(), response.get("confirmedBy").asText());
        assertEquals("100.00", response.get("netAmount").asText());
        assertEquals("15.00", response.get("vatAmount").asText());
        assertEquals("115.00", response.get("grossAmount").asText());
        assertEquals("PENDING", response.get("receiptRenderState").asText());
        assertEquals(1L, response.get("orderVersion").asLong());

        assertEquals("PAID", jdbc.queryForObject(
                "SELECT status FROM sales_order WHERE id=?", String.class, orderId));
        assertEquals(1L, jdbc.queryForObject(
                "SELECT version FROM sales_order WHERE id=?", Long.class, orderId));
        assertEquals(1L, count("order_payment", "order_id", orderId));
        assertEquals(1L, count("receipt", "order_id", orderId));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM document_job "
                + "WHERE receipt_id=? AND state='PENDING'", Long.class, receiptId));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM domain_event "
                + "WHERE event_type='ORDER_PAID' AND entity_id=? AND entity_version=1",
                Long.class, orderId));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM idempotency_record "
                + "WHERE resource_id=? AND state='COMPLETED'", Long.class, paymentId));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM order_payment p "
                + "JOIN sales_order o ON o.id=p.order_id WHERE p.id=? "
                + "AND p.net_amount=o.net_amount AND p.vat_amount=o.vat_amount "
                + "AND p.gross_amount=o.gross_total", Long.class, paymentId));
        assertNull(jdbc.queryForObject("SELECT invoice_id FROM receipt WHERE id=?",
                UUID.class, receiptId));
        String snapshot = jdbc.queryForObject("SELECT snapshot_json::text FROM receipt WHERE id=?",
                String.class, receiptId);
        assertEquals("115.00", json.readTree(snapshot).get("paidGross").asText());
        String html = jdbc.queryForObject("SELECT snapshot_html FROM receipt WHERE id=?",
                String.class, receiptId);
        assertTrue(html.contains("<h1>فاتورة ضريبية مبسطة</h1>"));
        assertTrue(html.contains("data:image/png;base64,"));
    }

    @Test void paymentAfterInvoiceFreezesThatInvoiceReferenceInReceipt() {
        UUID orderId = newOrder();
        actor(cashier);
        UUID invoiceId = invoices.issue(orderId, "invoice-before-payment-" + UUID.randomUUID())
                .resourceId();
        CommandResult result = payments.confirm(orderId,
                "payment-after-invoice-" + UUID.randomUUID());
        JsonNode response = json.readTree(result.bodyJson());
        UUID receiptId = UUID.fromString(response.get("receiptId").asText());

        assertEquals(invoiceId, jdbc.queryForObject(
                "SELECT invoice_id FROM receipt WHERE id=?", UUID.class, receiptId));
        JsonNode snapshot = json.readTree(jdbc.queryForObject(
                "SELECT snapshot_json::text FROM receipt WHERE id=?", String.class, receiptId));
        assertEquals(invoiceId.toString(), snapshot.get("invoiceIdAtPayment").asText());
        assertEquals(jdbc.queryForObject("SELECT number FROM invoice WHERE id=?",
                String.class, invoiceId), snapshot.get("invoiceNumberAtPayment").asText());
        OrderQueryService.Detail detail = queries.detail(orderId);
        assertEquals("PAID", detail.status());
        assertEquals(invoiceId, detail.invoice().id());
        assertEquals(cashier, detail.payment().confirmedBy());
        assertEquals("أمين اختبار السداد", detail.payment().confirmedByName());
        assertEquals(2L, jdbc.queryForObject(
                "SELECT version FROM sales_order WHERE id=?", Long.class, orderId));
    }

    @Test void paymentBeforeInvoiceKeepsReceiptReferencePermanentlyAbsent() {
        UUID orderId = newOrder();
        actor(cashier);
        JsonNode payment = json.readTree(payments.confirm(orderId,
                "payment-before-invoice-" + UUID.randomUUID()).bodyJson());
        UUID receiptId = UUID.fromString(payment.get("receiptId").asText());
        String originalSnapshot = jdbc.queryForObject(
                "SELECT snapshot_json::text FROM receipt WHERE id=?", String.class, receiptId);
        assertNull(jdbc.queryForObject("SELECT invoice_id FROM receipt WHERE id=?",
                UUID.class, receiptId));

        BusinessRuleException rejected = assertThrows(BusinessRuleException.class,
                () -> invoices.issue(orderId, "invoice-after-payment-" + UUID.randomUUID()));
        assertEquals("INVOICE_ORDER_STATE", rejected.code());

        assertEquals("PAID", jdbc.queryForObject(
                "SELECT status FROM sales_order WHERE id=?", String.class, orderId));
        assertNull(jdbc.queryForObject(
                "SELECT invoice_id FROM sales_order WHERE id=?", UUID.class, orderId));
        assertNull(jdbc.queryForObject("SELECT invoice_id FROM receipt WHERE id=?",
                UUID.class, receiptId));
        assertEquals(originalSnapshot, jdbc.queryForObject(
                "SELECT snapshot_json::text FROM receipt WHERE id=?", String.class, receiptId));
        JsonNode retained = json.readTree(originalSnapshot);
        assertTrue(retained.get("invoiceIdAtPayment").isNull());
        assertTrue(retained.get("invoiceNumberAtPayment").isNull());
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "UPDATE receipt SET invoice_id=? WHERE id=?", UUID.randomUUID(), receiptId));

        OrderQueryService.Detail detail = queries.detail(orderId);
        assertEquals("PAID", detail.status());
        assertNull(detail.invoice());
        assertEquals(receiptId, detail.payment().receiptId());
        assertNull(jdbc.queryForObject("SELECT invoice_id FROM receipt WHERE id=?",
                UUID.class, receiptId));
        assertEquals(1L, detail.version());
    }

    @Test void grantAndPendingStateAreRecheckedWithoutDuplicateEffects() {
        UUID orderId = newOrder();
        actor(manager);
        assertThrows(AccessDeniedException.class, () -> payments.confirm(orderId,
                "manager-no-cashier-" + UUID.randomUUID()));
        assertEquals(0L, count("order_payment", "order_id", orderId));

        actor(cashier);
        payments.confirm(orderId, "first-payment-" + UUID.randomUUID());
        BusinessRuleException second = assertThrows(BusinessRuleException.class,
                () -> payments.confirm(orderId, "different-key-" + UUID.randomUUID()));
        assertEquals("PAYMENT_ORDER_STATE", second.code());
        assertEquals(1L, count("order_payment", "order_id", orderId));
        assertEquals(1L, count("receipt", "order_id", orderId));
    }

    @Test void simultaneousClicksWithOneKeyReturnOneCommittedEffect() throws Exception {
        UUID orderId = newOrder();
        String key = "same-click-" + UUID.randomUUID();
        CountDownLatch gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> confirmAsCashier(orderId, key, gate));
            var second = pool.submit(() -> confirmAsCashier(orderId, key, gate));
            gate.countDown();
            CommandResult a = first.get(30, TimeUnit.SECONDS);
            CommandResult b = second.get(30, TimeUnit.SECONDS);
            assertEquals(a, b);
        }
        assertEquals(1L, count("order_payment", "order_id", orderId));
        assertEquals(1L, count("receipt", "order_id", orderId));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM domain_event "
                + "WHERE event_type='ORDER_PAID' AND entity_id=?", Long.class, orderId));
    }

    @Test void lateEventFailureRollsBackPaymentReceiptPaidStateAndCommandResult() throws Exception {
        UUID orderId = newOrder();
        String key = "late-failure-" + UUID.randomUUID();
        migrationSql("CREATE FUNCTION reject_test_payment_event() RETURNS TRIGGER "
                + "LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test late failure'; END $$; "
                + "CREATE TRIGGER reject_test_payment_event BEFORE INSERT ON domain_event "
                + "FOR EACH ROW WHEN (NEW.event_type='ORDER_PAID') "
                + "EXECUTE FUNCTION reject_test_payment_event()");
        try {
            actor(cashier);
            assertThrows(DataAccessException.class, () -> payments.confirm(orderId, key));
            assertEquals("PENDING_PAYMENT", jdbc.queryForObject(
                    "SELECT status FROM sales_order WHERE id=?", String.class, orderId));
            assertEquals(0L, count("order_payment", "order_id", orderId));
            assertEquals(0L, count("receipt", "order_id", orderId));
            assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM idempotency_record "
                    + "WHERE operation='payments.confirm' AND idempotency_key=?",
                    Long.class, key));
        } finally {
            migrationSql("DROP TRIGGER IF EXISTS reject_test_payment_event ON domain_event; "
                    + "DROP FUNCTION IF EXISTS reject_test_payment_event()");
        }
    }

    private CommandResult confirmAsCashier(UUID orderId, String key, CountDownLatch gate)
            throws Exception {
        actor(cashier);
        try {
            assertTrue(gate.await(10, TimeUnit.SECONDS));
            return payments.confirm(orderId, key);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private UUID newOrder() {
        actor(creator);
        return orders.create(new OrderCreateRequestDto("عميل دفع", "0512345678", null, null,
                "CATALOG", 0, List.of(new OrderItemRequestDto(item, 0L,
                new QuantityAmount(new BigDecimal("1.000")), null, null))),
                "order-for-payment-" + UUID.randomUUID()).resourceId();
    }

    private UUID user(String role, String displayName) {
        UUID id = UUID.randomUUID();
        String username = "payment" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,?, 'test',false)",
                id, username, username, displayName);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code=?", UUID.randomUUID(), id, role);
        return id;
    }

    private void actor(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }

    private long count(String table, String column, UUID id) {
        if (!List.of("order_payment", "receipt").contains(table)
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
}

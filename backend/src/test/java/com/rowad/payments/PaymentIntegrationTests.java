package com.rowad.payments;

import com.rowad.documents.InvoiceService;
import com.rowad.documents.render.TrustedSnapshotHtmlPolicy;
import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.orders.OrderService;
import com.rowad.orders.OrderQueryService;
import com.rowad.reporting.CurrentFinancialPositionQuery;
import com.rowad.reporting.ReportQueryDispatcher;
import com.rowad.reporting.ReportResult;
import com.rowad.reporting.ReportFilter;
import com.rowad.reporting.ReportPeriodResolver;
import com.rowad.reporting.ReportRegistry;
import com.rowad.shared.api.OrderCreateRequestDto;
import com.rowad.shared.api.OrderItemRequestDto;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.validation.OrderListQuery;
import com.rowad.shared.commands.CommandResult;
import com.rowad.testing.DisposableDatabaseGuard;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

/** Installment payments, receipts, jobs, events and idempotency commit as PostgreSQL units. */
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
    @Autowired private RefundService refunds;
    @Autowired private OrderQueryService queries;
    @Autowired private CurrentFinancialPositionQuery position;
    @Autowired private FinancialEventQuery financialEvents;
    @Autowired private ReportPeriodResolver periods;
    @Autowired private ReportRegistry reportRegistry;
    @Autowired private ReportQueryDispatcher reportQueries;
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

    @AfterEach void clearActor() {
        SecurityContextHolder.clearContext();
        if (manager != null) jdbc.update("DELETE FROM user_role WHERE user_id=? AND role_id="
                + "'00000000-0000-4000-8100-000000000003'", manager);
    }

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

    @Test void threeInstallmentsUseOneOrderAndCreatePartialReceiptsThenFullInvoice() {
        UUID orderId = newOrder();
        long linesBefore = jdbc.queryForObject("SELECT count(*) FROM order_line WHERE order_id=?",
                Long.class, orderId);
        actor(cashier);
        String firstKey = "installment-1-" + UUID.randomUUID();
        CommandResult first = payments.confirm(orderId,
                new MoneyAmount(new BigDecimal("30.00")), firstKey);
        assertEquals(first, payments.confirm(orderId,
                new MoneyAmount(new BigDecimal("30.00")), firstKey));
        JsonNode partial = json.readTree(first.bodyJson());
        assertEquals("PARTIALLY_PAID", partial.get("orderStatus").asText());
        assertEquals("85.00", partial.get("remainingBalance").asText());
        assertEquals("26.09", partial.get("netAmount").asText());
        assertEquals("3.91", partial.get("vatAmount").asText());
        assertEquals("installment-receipt-v1", jdbc.queryForObject(
                "SELECT template_version FROM receipt WHERE id=?", String.class,
                UUID.fromString(partial.get("receiptId").asText())));
        String partialHtml = jdbc.queryForObject("SELECT snapshot_html FROM receipt WHERE id=?",
                String.class, UUID.fromString(partial.get("receiptId").asText()));
        assertTrue(partialHtml.contains("إيصال دفعة جزئية"));
        TrustedSnapshotHtmlPolicy.validateHtml(partialHtml);
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM domain_event "
                + "WHERE event_type='ORDER_PAID' AND entity_id=?", Long.class, orderId));

        payments.confirm(orderId, new MoneyAmount(new BigDecimal("45.00")),
                "installment-2-" + UUID.randomUUID());
        JsonNode finalPayment = json.readTree(payments.confirm(orderId,
                new MoneyAmount(new BigDecimal("40.00")),
                "installment-3-" + UUID.randomUUID()).bodyJson());
        assertEquals("PAID", finalPayment.get("orderStatus").asText());
        assertEquals("0.00", finalPayment.get("remainingBalance").asText());
        assertEquals("40.00", finalPayment.get("grossAmount").asText());
        assertEquals(3L, count("order_payment", "order_id", orderId));
        assertEquals(3L, count("receipt", "order_id", orderId));
        assertEquals(linesBefore, jdbc.queryForObject(
                "SELECT count(*) FROM order_line WHERE order_id=?", Long.class, orderId));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM sales_order WHERE id=?",
                Long.class, orderId));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM domain_event "
                + "WHERE event_type='ORDER_PAID' AND entity_id=?", Long.class, orderId));
        String finalHtml = jdbc.queryForObject("SELECT snapshot_html FROM receipt WHERE id=?",
                String.class, UUID.fromString(finalPayment.get("receiptId").asText()));
        assertTrue(finalHtml.contains("<h1>فاتورة ضريبية مبسطة</h1>"));
        assertTrue(finalHtml.contains("115.00"));
        assertTrue(finalHtml.contains("صنف سداد اختباري"));
        TrustedSnapshotHtmlPolicy.validateHtml(finalHtml);
        assertEquals("tax-invoice-preview-v3", jdbc.queryForObject(
                "SELECT template_version FROM receipt WHERE id=?", String.class,
                UUID.fromString(finalPayment.get("receiptId").asText())));
        OrderQueryService.Detail detail = queries.detail(orderId);
        assertEquals(3, detail.payments().size());
        assertEquals("115.00", detail.paidTotal().asJson());
        assertEquals("0.00", detail.remainingBalance().asJson());
    }

    @Test void paymentCannotBeZeroOrExceedRemainingBalance() {
        UUID orderId = newOrder();
        actor(cashier);
        for (String invalid : List.of("0.00", "115.01")) {
            BusinessRuleException failure = assertThrows(BusinessRuleException.class,
                    () -> payments.confirm(orderId, new MoneyAmount(new BigDecimal(invalid)),
                            "invalid-payment-" + UUID.randomUUID()));
            assertEquals("PAYMENT_AMOUNT_EXCEEDS_BALANCE", failure.code());
        }
        payments.confirm(orderId, new MoneyAmount(new BigDecimal("30.00")),
                "valid-partial-" + UUID.randomUUID());
        BusinessRuleException failure = assertThrows(BusinessRuleException.class,
                () -> payments.confirm(orderId, new MoneyAmount(new BigDecimal("85.01")),
                        "invalid-balance-" + UUID.randomUUID()));
        assertEquals("PAYMENT_AMOUNT_EXCEEDS_BALANCE", failure.code());
        assertEquals(1L, count("order_payment", "order_id", orderId));
    }

    @Test void managerAndCashierCanTrackPartialOrdersWithTheRemainingBalance() {
        UUID orderId = newOrder();
        actor(cashier);
        payments.confirm(orderId, new MoneyAmount(new BigDecimal("30.00")),
                "tracking-partial-" + UUID.randomUUID());
        var filter = OrderListQuery.parse(java.util.Map.of(
                "status", "PARTIALLY_PAID", "search", "عميل دفع"));
        for (UUID viewer : List.of(manager, cashier)) {
            actor(viewer);
            var tracked = queries.list(filter).items().stream()
                    .filter(order -> order.id().equals(orderId)).findFirst().orElseThrow();
            assertEquals("0512345678", tracked.customerPhone());
            assertEquals("30.00", tracked.paidTotal().asJson());
            assertEquals("85.00", tracked.remainingBalance().asJson());
        }
    }

    @Test void currentFinancialPositionCountsPartialCollectionAndOutstandingBalance() {
        var before = financialEvents.currentPosition();
        UUID orderId = newOrder();
        actor(cashier);
        payments.confirm(orderId, new MoneyAmount(new BigDecimal("30.00")),
                "position-partial-" + UUID.randomUUID());
        var definition = reportRegistry.require("current-financial-position");
        var filter = ReportFilter.parse(definition, java.util.Map.of(
                "creatorId", creator.toString()));
        var partial = position.read(definition, filter, periods.resolve(definition, filter));
        assertEquals("85.00", partial.totals().get("pendingBalance"));
        assertEquals("30.00", partial.totals().get("currentlyPaid"));
        assertEquals("115.00", partial.totals().get("nonRefundedOrderValue"));
        assertEquals(new BigDecimal("85.00"), financialEvents.currentPosition()
                .pendingBalance().subtract(before.pendingBalance()));
        assertEquals(new BigDecimal("30.00"), financialEvents.currentPosition()
                .currentlyPaid().subtract(before.currentlyPaid()));
        assertEquals(1L, partial.rows().stream()
                .filter(row -> row.get("status").equals("PARTIALLY_PAID"))
                .findFirst().orElseThrow().get("orderCount"));
        payments.confirm(orderId, new MoneyAmount(new BigDecimal("85.00")),
                "position-final-" + UUID.randomUUID());
        var paid = position.read(definition, filter, periods.resolve(definition, filter));
        assertEquals("0.00", paid.totals().get("pendingBalance"));
        assertEquals("115.00", paid.totals().get("currentlyPaid"));
    }

    @Test void partialInstallmentsAppearInFinancialReportsWithoutInflatingOrderValues() {
        ReportResult vatBefore = report("internal-vat", Map.of("dateBasis", "event"));
        UUID orderId = newOrder();
        actor(cashier);
        payments.confirm(orderId, new MoneyAmount(new BigDecimal("30.00")),
                "reports-partial-" + UUID.randomUUID());

        var register = report("order-register", Map.of("creatorId", creator.toString()));
        assertEquals("115.00", register.totals().get("gross"));
        assertEquals("30.00", register.totals().get("paidTotal"));
        assertEquals("85.00", register.totals().get("remainingBalance"));
        assertEquals("30.00", register.rows().getFirst().get("paidTotal"));
        assertEquals("85.00", register.rows().getFirst().get("remainingBalance"));

        var current = report("current-financial-position",
                Map.of("creatorId", creator.toString()));
        var partial = current.rows().stream().filter(row ->
                "PARTIALLY_PAID".equals(row.get("status"))).findFirst().orElseThrow();
        assertEquals("30.00", partial.get("currentlyPaid"));
        assertEquals("85.00", partial.get("pendingBalance"));
        assertEquals("115.00", current.totals().get("nonRefundedOrderValue"));

        var activity = report("payment-refund-activity",
                Map.of("dateBasis", "event", "orderId", orderId.toString()));
        assertEquals(1L, activity.totalElements());
        assertEquals("30.00", activity.totals().get("grossCollections"));
        assertEquals("30.00", activity.rows().getFirst().get("gross"));

        var employee = report("sales-by-employee", Map.of("creatorId", creator.toString()));
        assertEquals("30.00", employee.totals().get("paidValue"));
        assertEquals("85.00", employee.totals().get("pendingValue"));
        var products = report("products-services", Map.of("creatorId", creator.toString()));
        assertEquals("115.00", products.totals().get("gross"));

        var vatPartial = report("internal-vat", Map.of("dateBasis", "event"));
        assertEquals(new BigDecimal("30.00"), decimal(vatPartial, "paidGross")
                .subtract(decimal(vatBefore, "paidGross")));
        assertEquals(new BigDecimal("3.91"), decimal(vatPartial, "paidVat")
                .subtract(decimal(vatBefore, "paidVat")));
        assertEquals(decimal(vatBefore, "issuedGross"), decimal(vatPartial, "issuedGross"));

        payments.confirm(orderId, new MoneyAmount(new BigDecimal("85.00")),
                "reports-final-" + UUID.randomUUID());
        var finalRegister = report("order-register", Map.of("creatorId", creator.toString()));
        assertEquals("115.00", finalRegister.totals().get("paidTotal"));
        assertEquals("0.00", finalRegister.totals().get("remainingBalance"));
        var finalActivity = report("payment-refund-activity",
                Map.of("dateBasis", "event", "orderId", orderId.toString()));
        assertEquals(2L, finalActivity.totalElements());
        assertEquals("115.00", finalActivity.totals().get("grossCollections"));
        assertEquals(new BigDecimal("115.00"), decimal(report("internal-vat",
                Map.of("dateBasis", "event")), "paidGross")
                .subtract(decimal(vatBefore, "paidGross")));

        actor(manager);
        refunds.confirm(orderId, null, "reports-refund-" + UUID.randomUUID());
        var refundedRegister = report("order-register",
                Map.of("creatorId", creator.toString()));
        assertEquals("115.00", refundedRegister.totals().get("paidTotal"));
        assertEquals("0.00", refundedRegister.totals().get("remainingBalance"));
        var refundedPosition = report("current-financial-position",
                Map.of("creatorId", creator.toString()));
        assertEquals("0.00", refundedPosition.totals().get("currentlyPaid"));
        assertEquals("115.00", refundedPosition.totals().get("recordedRefunds"));
        var refundedActivity = report("payment-refund-activity",
                Map.of("dateBasis", "event", "orderId", orderId.toString()));
        assertEquals(3L, refundedActivity.totalElements());
        assertEquals("115.00", refundedActivity.totals().get("grossCollections"));
        assertEquals("115.00", refundedActivity.totals().get("refundOutflow"));
        assertEquals("0.00", refundedActivity.totals().get("netCollections"));
        assertEquals(new BigDecimal("115.00"), decimal(report("internal-vat",
                Map.of("dateBasis", "event")), "refundedGross")
                .subtract(decimal(vatBefore, "refundedGross")));
    }

    private ReportResult report(String key, Map<String, String> values) {
        var definition = reportRegistry.require(key);
        var filter = ReportFilter.parse(definition, values);
        return reportQueries.read(definition, filter);
    }

    private static BigDecimal decimal(ReportResult result, String key) {
        return new BigDecimal((String) result.totals().get(key));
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

    @Test void simultaneousInstallmentsCannotOverdrawTheOriginalOrder() throws Exception {
        UUID orderId = newOrder();
        CountDownLatch gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> attemptSeventy(orderId, gate));
            var second = pool.submit(() -> attemptSeventy(orderId, gate));
            gate.countDown();
            assertEquals(Set.of("PARTIALLY_PAID", "PAYMENT_AMOUNT_EXCEEDS_BALANCE"),
                    Set.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS)));
        }
        assertEquals(new BigDecimal("70.00"), jdbc.queryForObject(
                "SELECT sum(gross_amount) FROM order_payment WHERE order_id=?",
                BigDecimal.class, orderId));
        assertEquals(1L, count("receipt", "order_id", orderId));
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

    private String attemptSeventy(UUID orderId, CountDownLatch gate) throws Exception {
        actor(cashier);
        try {
            assertTrue(gate.await(10, TimeUnit.SECONDS));
            try {
                return json.readTree(payments.confirm(orderId,
                        new MoneyAmount(new BigDecimal("70.00")),
                        "concurrent-installment-" + UUID.randomUUID()).bodyJson())
                        .get("orderStatus").asText();
            } catch (BusinessRuleException expected) {
                return expected.code();
            }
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

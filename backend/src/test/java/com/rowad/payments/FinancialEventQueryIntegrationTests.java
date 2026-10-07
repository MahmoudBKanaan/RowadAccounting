package com.rowad.payments;

import com.rowad.identity.SessionActor;
import com.rowad.documents.InvoiceService;
import com.rowad.orders.OrderService;
import com.rowad.reporting.EmployeeSalesQuery;
import com.rowad.reporting.FinancialReportQuery;
import com.rowad.reporting.PaymentRefundActivityQuery;
import com.rowad.reporting.ReportFilter;
import com.rowad.reporting.ReportPeriodResolver;
import com.rowad.reporting.ReportRegistry;
import com.rowad.reporting.ReportResult;
import com.rowad.shared.api.OrderCreateRequestDto;
import com.rowad.shared.api.OrderItemRequestDto;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.testing.DisposableDatabaseGuard;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class FinancialEventQueryIntegrationTests {
    private static final UUID PRINTING =
            UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String SCHEMA = "rowad_financial_query_"
            + UUID.randomUUID().toString().replace("-", "");
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private static final BigDecimal AMOUNT = new BigDecimal("115.00");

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

    @TestConfiguration
    static class FixedTime {
        @Bean @Primary MutableClock financialQueryClock() { return new MutableClock(); }
    }

    static class MutableClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.EPOCH);
        void set(String time) { now.set(Instant.parse(time)); }
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now.get(); }
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private OrderService orders;
    @Autowired private PaymentService payments;
    @Autowired private RefundService refunds;
    @Autowired private InvoiceService invoices;
    @Autowired private FinancialReportQuery report;
    @Autowired private PaymentRefundActivityQuery activityQuery;
    @Autowired private EmployeeSalesQuery employeeQuery;
    @Autowired private ReportRegistry reportRegistry;
    @Autowired private ReportPeriodResolver periods;
    @Autowired private MutableClock clock;
    private UUID creator;
    private UUID cashier;
    private UUID manager;
    private UUID item;

    @BeforeEach void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        creator = user("EMPLOYEE");
        cashier = user("CASHIER");
        manager = user("SYSTEM_MANAGER");
        item = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'صنف تقرير اختباري',?,'PRODUCT','قطعة',115.00,true)",
                item, PRINTING);
    }

    @AfterEach void clearActor() {
        SecurityContextHolder.clearContext();
        if (manager != null) jdbc.update("DELETE FROM user_role WHERE user_id=? AND role_id="
                + "'00000000-0000-4000-8100-000000000003'", manager);
    }

    @Test void septemberPaymentAndOctoberRefundUseTheirOwnEventDates() {
        clock.set("2026-09-30T20:59:59Z"); // 23:59:59 Riyadh
        UUID order = newOrder();
        actor(cashier);
        invoices.issue(order, key());
        payments.confirm(order, key());
        clock.set("2026-09-30T21:00:00Z"); // 00:00:00 Riyadh, 1 October
        actor(manager);
        refunds.confirm(order, null, key());

        var september = report.activity(LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30));
        var october = report.activity(LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 31));
        assertEquals(1, september.events().size());
        assertEquals(FinancialEventQuery.EventType.PAYMENT,
                september.events().getFirst().type());
        assertEquals(AMOUNT, september.grossCollections());
        assertEquals(ZERO, september.refundOutflow());
        assertEquals(AMOUNT, september.netCollections());
        assertEquals(AMOUNT, september.events().getFirst().signedGrossAmount());
        assertEquals(1, october.events().size());
        assertEquals(FinancialEventQuery.EventType.REFUND,
                october.events().getFirst().type());
        assertEquals(ZERO, october.grossCollections());
        assertEquals(AMOUNT, october.refundOutflow());
        assertEquals(AMOUNT.negate(), october.netCollections());
        assertEquals(AMOUNT.negate(), october.events().getFirst().signedGrossAmount());

        ReportResult septemberActivity = activity(LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30), Map.of("orderId", order.toString()));
        ReportResult octoberActivity = activity(LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 31), Map.of("orderId", order.toString()));
        assertEquals(1L, septemberActivity.totalElements());
        assertEquals("115.00", septemberActivity.totals().get("grossCollections"));
        assertEquals("0.00", septemberActivity.totals().get("refundOutflow"));
        assertEquals("115.00", septemberActivity.totals().get("netCollections"));
        assertEquals(cashier.toString(), septemberActivity.rows().getFirst().get("actorId"));
        assertEquals("PAYMENT", septemberActivity.rows().getFirst().get("eventType"));
        assertEquals("115.00", septemberActivity.rows().getFirst().get("signedGross"));
        assertEquals(1L, octoberActivity.totalElements());
        assertEquals("0.00", octoberActivity.totals().get("grossCollections"));
        assertEquals("115.00", octoberActivity.totals().get("refundOutflow"));
        assertEquals("-115.00", octoberActivity.totals().get("netCollections"));
        assertEquals(manager.toString(), octoberActivity.rows().getFirst().get("actorId"));
        assertEquals("REFUND", octoberActivity.rows().getFirst().get("eventType"));
        assertEquals("-115.00", octoberActivity.rows().getFirst().get("signedGross"));
        assertEquals(0L, activity(LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 31), Map.of("actorId", cashier.toString(),
                        "orderId", order.toString())).totalElements());
        assertEquals(0L, activity(LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 31), Map.of("eventType", "PAYMENT",
                        "orderId", order.toString())).totalElements());

        ReportResult employee = employee(LocalDate.of(2026, 9, 30),
                LocalDate.of(2026, 9, 30), "creation", Map.of("creatorId", creator.toString()));
        assertEquals(1L, employee.totalElements());
        assertEquals(creator.toString(), employee.rows().getFirst().get("creatorId"));
        assertEquals(1L, employee.totals().get("orderCount"));
        assertEquals("115.00", employee.totals().get("createdValue"));
        assertEquals("115.00", employee.totals().get("issuedValue"));
        assertEquals("0.00", employee.totals().get("paidValue"));
        assertEquals("0.00", employee.totals().get("pendingValue"));
        assertEquals("115.00", employee.totals().get("refundedValue"));
        assertEquals("0.00", employee.totals().get("discount"));
        assertEquals(1L, employee(LocalDate.of(2026, 9, 30),
                LocalDate.of(2026, 9, 30), "issue",
                Map.of("creatorId", creator.toString())).totalElements());
        assertEquals(0L, employee(LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 31), "issue",
                Map.of("creatorId", creator.toString())).totalElements());
        assertEquals(0L, employee(LocalDate.of(2026, 9, 30),
                LocalDate.of(2026, 9, 30), "creation",
                Map.of("creatorId", cashier.toString())).totalElements());

        var current = report.currentPosition();
        assertEquals(ZERO, current.pendingBalance());
        assertEquals(ZERO, current.currentlyPaid());
        assertEquals(AMOUNT, current.refundedOrderValue());
        assertEquals(ZERO, current.nonRefundedOrderValue());
        assertEquals(AMOUNT, current.recordedRefunds());

        pendingPaidAndRefundedOrdersStayDistinctFromPeriodCollections();
    }

    private void pendingPaidAndRefundedOrdersStayDistinctFromPeriodCollections() {
        clock.set("2026-09-25T10:00:00Z");
        UUID pending = newOrder();
        UUID paid = newOrder();
        UUID refunded = newOrder();
        actor(cashier);
        invoices.issue(paid, key());
        payments.confirm(paid, key());
        payments.confirm(refunded, key());
        clock.set("2026-10-15T10:00:00Z");
        actor(manager);
        refunds.confirm(refunded, null, key());

        var current = report.currentPosition();
        assertEquals(AMOUNT, current.pendingBalance());
        assertEquals(AMOUNT, current.currentlyPaid());
        assertEquals(new BigDecimal("230.00"), current.refundedOrderValue());
        assertEquals(new BigDecimal("230.00"), current.nonRefundedOrderValue());
        assertEquals(new BigDecimal("230.00"), current.recordedRefunds());
        assertEquals(new BigDecimal("345.00"), report.activity(
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30)).netCollections());
        assertEquals(new BigDecimal("-230.00"), report.activity(
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31)).netCollections());
        assertEquals("PENDING_PAYMENT", jdbc.queryForObject(
                "SELECT status FROM sales_order WHERE id=?", String.class, pending));
        ReportResult employee = employee(LocalDate.of(2026, 9, 25),
                LocalDate.of(2026, 9, 25), "creation", Map.of("creatorId", creator.toString()));
        assertEquals(1L, employee.totalElements());
        assertEquals(3L, employee.totals().get("orderCount"));
        assertEquals("345.00", employee.totals().get("createdValue"));
        assertEquals("115.00", employee.totals().get("issuedValue"));
        assertEquals("115.00", employee.totals().get("paidValue"));
        assertEquals("115.00", employee.totals().get("pendingValue"));
        assertEquals("115.00", employee.totals().get("refundedValue"));
        assertEquals("0.00", employee.totals().get("discount"));
        ReportResult paidOnly = employee(LocalDate.of(2026, 9, 25),
                LocalDate.of(2026, 9, 25), "creation", Map.of("creatorId", creator.toString(),
                        "status", "PAID", "itemId", item.toString()));
        assertEquals(1L, paidOnly.totals().get("orderCount"));
        assertEquals("115.00", paidOnly.totals().get("paidValue"));
        assertEquals("0.00", paidOnly.totals().get("refundedValue"));
        ReportResult issue = employee(LocalDate.of(2026, 9, 25),
                LocalDate.of(2026, 9, 25), "issue", Map.of("creatorId", creator.toString()));
        assertEquals(1L, issue.totals().get("orderCount"));
        assertEquals("115.00", issue.totals().get("issuedValue"));

        clock.set("2026-09-26T10:00:00Z");
        newOrder(5);
        ReportResult discounted = employee(LocalDate.of(2026, 9, 26),
                LocalDate.of(2026, 9, 26), "creation",
                Map.of("creatorId", creator.toString()));
        assertEquals(1L, discounted.totals().get("orderCount"));
        assertEquals("109.25", discounted.totals().get("createdValue"));
        assertEquals("109.25", discounted.totals().get("pendingValue"));
        assertEquals("5.75", discounted.totals().get("discount"));
    }

    private UUID newOrder() {
        return newOrder(0);
    }

    private UUID newOrder(int discountPercent) {
        actor(creator);
        UUID orderId = orders.create(new OrderCreateRequestDto("عميل أحداث مالية", "0512345678", null, null,
                "CATALOG", discountPercent, List.of(new OrderItemRequestDto(item, 0L,
                new QuantityAmount(new BigDecimal("1.000")), null, null))), key()).resourceId();
        // This fixture sets business dates deliberately; the production create
        // command uses the database clock rather than this test payment clock.
        jdbc.update("UPDATE sales_order SET created_at=? WHERE id=?",
                java.sql.Timestamp.from(clock.instant()), orderId);
        return orderId;
    }

    private UUID user(String role) {
        UUID id = UUID.randomUUID();
        String username = "financial" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,?, 'test',false)",
                id, username, username, "مستخدم اختبار التقرير");
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code=?", UUID.randomUUID(), id, role);
        return id;
    }

    private void actor(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }

    private String key() { return "financial-query-" + UUID.randomUUID(); }

    private ReportResult activity(LocalDate from, LocalDate to, Map<String, String> values) {
        var definition = reportRegistry.require("payment-refund-activity");
        Map<String, String> raw = new LinkedHashMap<>(values);
        raw.put("dateBasis", "event");
        raw.put("from", from.toString());
        raw.put("to", to.toString());
        ReportFilter filter = ReportFilter.parse(definition, raw);
        return activityQuery.read(definition, filter, periods.resolve(definition, filter));
    }

    private ReportResult employee(LocalDate from, LocalDate to, String basis,
            Map<String, String> values) {
        var definition = reportRegistry.require("sales-by-employee");
        Map<String, String> raw = new LinkedHashMap<>(values);
        raw.put("dateBasis", basis);
        raw.put("from", from.toString());
        raw.put("to", to.toString());
        ReportFilter filter = ReportFilter.parse(definition, raw);
        return employeeQuery.read(definition, filter, periods.resolve(definition, filter));
    }
}

package com.rowad.tasks;

import com.rowad.dashboard.DashboardService;
import com.rowad.identity.AuthorizationPolicy;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.reporting.ReportController;
import com.rowad.reporting.ReportResult;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.LinkedMultiValueMap;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

/** Fixed-clock date qualification; the pending-only acceptance test intentionally exposes C98-D01. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FinancialDateSemanticsTests {
    private static final UUID PRINTING = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final Instant MONTH = Instant.parse("2026-09-30T21:00:00Z");
    private static final Instant NOW = Instant.parse("2026-10-07T10:00:00Z");
    private static TaskAcceptanceScope scope;
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry registry) throws Exception {
        scope = TaskAcceptanceScope.open("rowad_financial_dates_");
        scope.bind(registry);
    }
    @AfterAll static void cleanup() throws Exception { if (scope != null) scope.close(); }
    @AfterEach void clearActor() { TaskAcceptanceScope.clearActor(); }
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired ReportController reports;
    @Autowired AuthorizationPolicy authorization;
    @Autowired BusinessMutationInterceptor mutations;
    @Autowired ObjectMapper json;
    private UUID creator, cashier, manager, item, oldCreated, partial, refunded;

    @BeforeAll void seed() {
        creator = scope.user(jdbc, "EMPLOYEE", "منشئ تواريخ اصطناعي");
        cashier = scope.user(jdbc, "CASHIER", "أمين تواريخ اصطناعي");
        manager = scope.user(jdbc, "SYSTEM_MANAGER", "مدير تواريخ اصطناعي");
        item = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'منتج تواريخ اصطناعي',?,'PRODUCT','قطعة',115.00,true)", item, PRINTING);
        oldCreated = order("2026-09-30T20:00:00Z");
        pay(oldCreated, MONTH.minusNanos(1000), "20.00", "3.00", "23.00", false);
        pay(oldCreated, Instant.parse("2026-10-01T09:00:00Z"), "80.00", "12.00", "92.00", true);
        UUID installments = order(MONTH.toString());
        pay(installments, MONTH, "20.00", "3.00", "23.00", false);
        pay(installments, Instant.parse("2026-10-06T09:00:00Z"), "80.00", "12.00", "92.00", true);
        partial = order("2026-10-01T09:00:00Z");
        pay(partial, Instant.parse("2026-10-02T09:00:00Z"), "20.00", "3.00", "23.00", false);
        refunded = order("2026-10-01T09:00:00Z");
        UUID refundPayment = pay(refunded, Instant.parse("2026-10-02T09:00:00Z"), "100.00", "15.00", "115.00", true);
        transactions.executeWithoutResult(tx -> {
            jdbc.update("INSERT INTO order_refund(id,order_id,payment_id,confirmed_by,refunded_at,"
                    + "net_amount,vat_amount,gross_amount) VALUES (?,?,?,?,?,100.00,15.00,115.00)",
                    UUID.randomUUID(), refunded, refundPayment, manager,
                    Timestamp.from(Instant.parse("2026-10-05T09:00:00Z")));
            jdbc.update("UPDATE sales_order SET status='REFUNDED',version=version+1 WHERE id=?", refunded);
        });
        order("2026-10-01T09:00:00Z"); // Unpaid; no financial event.
        full(order("2026-10-01T09:00:00Z"), NOW.plusNanos(1000));
        full(order(NOW.plusNanos(1000).toString()), NOW.plusNanos(1000));
        full(order("2026-09-28T09:00:00Z"), Instant.parse("2026-09-29T09:00:00Z"));
        full(order("2026-10-03T09:00:00Z"), NOW);
        full(order(MONTH.toString()), MONTH);
        assertEquals(10, jdbc.queryForObject("SELECT count(*) FROM sales_order", Integer.class));
        assertEquals(11, jdbc.queryForObject("SELECT count(*) FROM order_payment", Integer.class));
        assertEquals(11, jdbc.queryForObject("SELECT count(*) FROM receipt", Integer.class));
    }

    @Test void collectionsAndRefundsUseTheirOwnRiyadhTransactionDay() {
        events("2026-09-30", "23.00", "0.00", "23.00", 1);
        events("2026-10-01", "230.00", "0.00", "230.00", 3);
        events("2026-10-02", "138.00", "0.00", "138.00", 2);
        events("2026-10-05", "0.00", "115.00", "-115.00", 1);
        events("2026-10-06", "92.00", "0.00", "92.00", 1);
        events("2026-10-07", "345.00", "0.00", "345.00", 3);
        ReportResult october = read("payment-refund-activity", Map.of("from", "2026-10-01", "to", "2026-10-31"));
        assertEquals("805.00", october.totals().get("grossCollections"));
        assertEquals("115.00", october.totals().get("refundOutflow"));
        assertEquals("690.00", october.totals().get("netCollections"));
        assertTrue(october.rows().stream().filter(r -> r.get("eventType").equals("REFUND"))
                .allMatch(r -> r.get("actorId").equals(manager.toString())));
        assertTrue(october.rows().stream().filter(r -> r.get("eventType").equals("PAYMENT"))
                .allMatch(r -> r.get("actorId").equals(cashier.toString())));
    }

    @Test void creationCohortCurrentPositionDiffersFromEventMovement() {
        ReportResult register = read("order-register", Map.of("from", "2026-10-01", "to", "2026-10-31"));
        assertEquals(8L, register.totalElements());
        assertEquals("920.00", register.totals().get("gross"));
        assertTrue(register.rows().stream().noneMatch(r -> oldCreated.toString().equals(r.get("id"))));
        ReportResult oldEvent = read("payment-refund-activity", Map.of("from", "2026-10-01", "to", "2026-10-31", "orderId", oldCreated.toString()));
        assertEquals("92.00", oldEvent.totals().get("grossCollections"));
        assertEquals(1L, oldEvent.totalElements());
        Map<String,Object> october = read("current-financial-position", Map.of("from", "2026-10-01", "to", "2026-10-31")).totals();
        assertEquals(8L, october.get("orderCount"));
        assertEquals("207.00", october.get("pendingBalance"));
        assertEquals("598.00", october.get("currentlyPaid"));
        assertEquals("115.00", october.get("recordedRefunds"));
        Map<String,Object> old = read("current-financial-position", Map.of("from", "2026-09-30", "to", "2026-09-30")).totals();
        assertEquals("115.00", old.get("currentlyPaid")); // Current paid amount, not that day's SAR23 collection.
        assertEquals("0.00", old.get("pendingBalance"));
        Map<String,Object> all = read("current-financial-position", Map.of()).totals();
        assertEquals("828.00", all.get("currentlyPaid"));
        assertEquals("207.00", all.get("pendingBalance"));
        assertEquals("1035.00", all.get("nonRefundedOrderValue"));
        assertEquals("115.00", all.get("refundedOrderValue"));
    }

    @Test void monthlySalesRequireCurrentPaidCreationAndFinalPaymentInMonth() {
        Map<String,String> own = dashboard(creator, NOW);
        assertEquals("3", own.get("SALES_THIS_MONTH_COUNT"));
        assertEquals("345.00", own.get("SALES_THIS_MONTH_AMOUNT"));
        assertEquals("7", own.get("ORDERS_PAID")); // All-time current paid is a different measure.
        assertEquals("7", own.get("ORDERS_THIS_MONTH"));
        assertEquals(own, dashboard(manager, NOW));
        assertEquals("1", dashboard(creator, MONTH).get("SALES_THIS_MONTH_COUNT"));
        assertEquals("115.00", dashboard(creator, MONTH).get("SALES_THIS_MONTH_AMOUNT"));
        assertEquals("1", dashboard(creator, MONTH.minusNanos(1000)).get("SALES_THIS_MONTH_COUNT"));
        assertEquals("0", dashboard(creator, Instant.parse("2026-10-31T21:00:00Z")).get("SALES_THIS_MONTH_COUNT"));
    }

    @Test void monthlySalesRespectInclusiveNowAndFinalInstallmentNotFirstPayment() {
        assertEquals("2", dashboard(creator, NOW.minusNanos(1000)).get("SALES_THIS_MONTH_COUNT"));
        assertEquals("230.00", dashboard(creator, NOW.minusNanos(1000)).get("SALES_THIS_MONTH_AMOUNT"));
        assertEquals("3", dashboard(creator, NOW).get("SALES_THIS_MONTH_COUNT"));
        assertEquals("5", dashboard(creator, NOW.plusNanos(1000)).get("SALES_THIS_MONTH_COUNT"));
        assertEquals("575.00", dashboard(creator, NOW.plusNanos(1000)).get("SALES_THIS_MONTH_AMOUNT"));
        // At Riyadh midnight, the SAR23 first installment is present, but its later final payment excludes that order.
        assertEquals("1", dashboard(creator, MONTH).get("SALES_THIS_MONTH_COUNT"));
    }

    @Test void pendingMetricExcludesPartialPerInstruction98() {
        assertEquals("PARTIALLY_PAID", jdbc.queryForObject("SELECT status FROM sales_order WHERE id=?", String.class, partial));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM sales_order WHERE status='PENDING_PAYMENT'", Integer.class));
        assertEquals("1", dashboard(creator, NOW).get("ORDERS_PENDING"),
                "C98-D01: pending-only requirement excludes the separately PARTIALLY_PAID order; baseline returns 2");
    }

    private void events(String day, String collections, String refunds, String net, long count) {
        ReportResult result = read("payment-refund-activity", Map.of("from", day, "to", day));
        assertEquals(count, result.totalElements());
        assertEquals(collections, result.totals().get("grossCollections"));
        assertEquals(refunds, result.totals().get("refundOutflow"));
        assertEquals(net, result.totals().get("netCollections"));
    }
    private ReportResult read(String type, Map<String,String> filters) {
        TaskAcceptanceScope.actor(manager, 0);
        var raw = new LinkedMultiValueMap<String,String>(); filters.forEach(raw::add);
        return reports.get(type, raw).getBody();
    }
    private Map<String,String> dashboard(UUID actor, Instant instant) {
        TaskAcceptanceScope.actor(actor, 0);
        return new DashboardService(jdbc, authorization, mutations, json, Clock.fixed(instant, ZoneOffset.UTC))
                .read().availableMetrics().stream().collect(Collectors.toMap(DashboardService.MetricValue::key,
                        DashboardService.MetricValue::value));
    }
    private UUID order(String created) {
        UUID id = UUID.randomUUID();
        transactions.executeWithoutResult(tx -> {
            jdbc.update("INSERT INTO sales_order(id,number_value,created_by,pricing_mode,discount_pct,"
                    + "total_before_discount,discount_amount,net_amount,vat_amount,gross_total,created_at,updated_at) "
                    + "VALUES (?,nextval('order_number_seq'),?,'CATALOG',0,115,0,100,15,115,?::timestamptz,?::timestamptz)", id, creator, created, created);
            jdbc.update("INSERT INTO order_line(id,order_id,position,catalog_item_id,category_id,"
                    + "category_code_snapshot,category_name_snapshot,kind_snapshot,name_snapshot,unit_snapshot,"
                    + "catalog_price_gross_snapshot,applied_unit_price_gross,quantity,vat_rate_pct,gross_before_discount,"
                    + "discount_amount,net_amount,vat_amount,gross_after_discount,catalog_version_snapshot) "
                    + "VALUES (?,?,1,?,?,'PRINTING','الطباعة','PRODUCT','منتج تواريخ اصطناعي','قطعة',115,115,1,15,115,0,100,15,115,0)",
                    UUID.randomUUID(), id, item, PRINTING);
        });
        return id;
    }
    private void full(UUID order, Instant time) { pay(order, time, "100.00", "15.00", "115.00", true); }
    private UUID pay(UUID order, Instant time, String net, String vat, String gross, boolean complete) {
        UUID payment = UUID.randomUUID();
        transactions.executeWithoutResult(tx -> {
            jdbc.update("INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,net_amount,vat_amount,gross_amount) "
                    + "VALUES (?,?,?,?,?,?,?)", payment, order, cashier, Timestamp.from(time), new BigDecimal(net), new BigDecimal(vat), new BigDecimal(gross));
            jdbc.update("INSERT INTO receipt(id,payment_id,order_id,number_value,issued_by,issued_at,snapshot_json,"
                    + "snapshot_html,template_version) VALUES (?,?,?,nextval('receipt_number_seq'),?,?,'{}'::jsonb,'لقطة اختبار','test-v1')",
                    UUID.randomUUID(), payment, order, cashier, Timestamp.from(time));
            jdbc.update("UPDATE sales_order SET status=?,version=version+1 WHERE id=?", complete ? "PAID" : "PARTIALLY_PAID", order);
        });
        return payment;
    }
}

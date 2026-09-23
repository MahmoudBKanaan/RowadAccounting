package com.rowad.reporting;

import com.rowad.identity.SessionActor;
import com.rowad.payments.PaymentService;
import com.rowad.payments.RefundService;
import com.rowad.testing.DisposableDatabaseGuard;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OrderPositionIntegrationTests {
    private static final UUID PRINTING =
            UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String SCHEMA = "rowad_order_position_"
            + UUID.randomUUID().toString().replace("-", "");
    private static final LocalDate DAY = LocalDate.of(2026, 9, 15);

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

    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired PaymentService payments;
    @Autowired RefundService refunds;
    @Autowired ReportRegistry registry;
    @Autowired ReportPeriodResolver periods;
    @Autowired OrderRegisterQuery register;
    @Autowired CurrentFinancialPositionQuery position;
    @Autowired ProductServiceQuery products;

    private UUID creator;
    private UUID otherCreator;
    private UUID cashier;
    private UUID manager;
    private UUID itemA;
    private UUID itemB;
    private UUID pending;
    private UUID paid;
    private UUID refunded;

    @BeforeAll void seed() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        creator = user("EMPLOYEE", "منشئ أول");
        otherCreator = user("EMPLOYEE", "منشئ ثان");
        cashier = user("CASHIER", "أمين الصندوق");
        manager = user("SYSTEM_MANAGER", "المدير");
        itemA = item("الصنف الأول");
        itemB = item("الصنف الثاني");
        pending = order(creator, "عميل ألف", "0512345678", 10, itemA, itemB);
        paid = order(otherCreator, "عميل باء", "0598765432", 0, itemB);
        refunded = order(creator, null, null, 0, itemA);
        actor(cashier);
        payments.confirm(paid, key());
        payments.confirm(refunded, key());
        actor(manager);
        refunds.confirm(refunded, null, key());
        transactions.executeWithoutResult(ignored -> {
            UUID invoice = UUID.randomUUID();
            jdbc.update("INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,"
                    + "snapshot_json,snapshot_html,template_version) VALUES (?,?,"
                    + "nextval('invoice_number_seq'),?,CURRENT_TIMESTAMP,CAST('{}' AS jsonb),"
                    + "'<p>فاتورة اختبار</p>','test-v1')", invoice, pending, creator);
            jdbc.update("UPDATE sales_order SET invoice_id=?,version=version+1 WHERE id=?",
                    invoice, pending);
        });
    }

    @AfterEach void clearActor() { SecurityContextHolder.clearContext(); }

    @Test void registerFiltersReturnWholeOrdersAndSavedMoney() {
        var def = registry.require("order-register");
        ReportResult all = register.read(def, filter(def, Map.of("from", DAY.toString(),
                "to", DAY.toString())), period(def, Map.of("from", DAY.toString(),
                "to", DAY.toString())));
        assertEquals(3, all.totalElements());
        assertEquals("437.00", all.totals().get("gross"));
        assertEquals("380.00", all.totals().get("net"));
        assertEquals("57.00", all.totals().get("vat"));
        assertEquals("23.00", all.totals().get("discount"));
        ReportResult item = readRegister(Map.of("itemId", itemA.toString()));
        assertEquals(2, item.totalElements());
        assertEquals("322.00", item.totals().get("gross"));
        assertTrue(item.rows().stream().anyMatch(row -> row.get("id").equals(pending.toString())
                && row.get("gross").equals("207.00")));
        assertEquals(1, readRegister(Map.of("customer", "ألف")).totalElements());
        assertEquals(1, readRegister(Map.of("customerPhone", "0512345678")).totalElements());
        assertEquals(1, readRegister(Map.of("issueState", "ISSUED")).totalElements());
        assertEquals(2, readRegister(Map.of("issueState", "UNISSUED")).totalElements());
        assertEquals(1, readRegister(Map.of("status", "PAID")).totalElements());
        assertEquals(2, readRegister(Map.of("creatorId", creator.toString())).totalElements());
        String number = jdbc.queryForObject("SELECT lpad(number_value::text,8,'0') "
                + "FROM sales_order WHERE id=?", String.class, pending);
        assertEquals(1, readRegister(Map.of("number", number)).totalElements());
        assertEquals(0, readRegister(Map.of("customer", "%")).totalElements());
    }

    @Test void currentPositionSeparatesPendingPaidAndRefundedWithoutDoubleSubtraction() {
        ReportResult all = readPosition(Map.of());
        assertEquals(3L, all.totals().get("orderCount"));
        assertEquals("207.00", all.totals().get("pendingBalance"));
        assertEquals("115.00", all.totals().get("currentlyPaid"));
        assertEquals("115.00", all.totals().get("recordedRefunds"));
        assertEquals("322.00", all.totals().get("nonRefundedOrderValue"));
        assertEquals("115.00", all.totals().get("refundedOrderValue"));
        ReportResult itemAResult = readPosition(Map.of("itemId", itemA.toString()));
        assertEquals("207.00", itemAResult.totals().get("pendingBalance"));
        assertEquals("0.00", itemAResult.totals().get("currentlyPaid"));
        assertEquals("115.00", itemAResult.totals().get("recordedRefunds"));
        assertEquals("207.00", itemAResult.totals().get("nonRefundedOrderValue"));
        assertEquals("115.00", readPosition(Map.of("creatorId", otherCreator.toString()))
                .totals().get("currentlyPaid"));
        assertTrue(all.filterDescription().get("نوع القياس").contains("ليست مقبوضات"));
    }

    @Test void productReportAllocatesDiscountOnlyToMatchingSavedLines() {
        var definition = registry.require("products-services");
        var filter = ReportFilter.parse(definition, Map.of("itemId", itemA.toString(),
                "status", "PENDING_PAYMENT", "dateBasis", "creation"));
        var result = products.read(definition, filter, periods.resolve(definition, filter));
        assertEquals(1, result.totalElements());
        assertEquals("11.50", result.totals().get("discount"));
        assertEquals("90.00", result.totals().get("net"));
        assertEquals("13.50", result.totals().get("vat"));
        assertEquals("103.50", result.totals().get("gross"));
        assertEquals("207.00", readRegister(Map.of("itemId", itemA.toString(),
                "status", "PENDING_PAYMENT")).totals().get("gross"));
    }

    private ReportResult readRegister(Map<String, String> raw) {
        var def = registry.require("order-register");
        var filter = filter(def, raw);
        return register.read(def, filter, periods.resolve(def, filter));
    }

    private ReportResult readPosition(Map<String, String> raw) {
        var def = registry.require("current-financial-position");
        var filter = filter(def, raw);
        return position.read(def, filter, periods.resolve(def, filter));
    }

    private ReportFilter filter(ReportRegistry.Definition def, Map<String, String> raw) {
        return ReportFilter.parse(def, raw);
    }

    private ReportPeriodResolver.Period period(ReportRegistry.Definition def, Map<String, String> raw) {
        return periods.resolve(def, filter(def, raw));
    }

    private UUID user(String role, String name) {
        UUID id = UUID.randomUUID();
        String username = "reportpos" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,?, 'test',false)",
                id, username, username, name);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role WHERE code=?",
                UUID.randomUUID(), id, role);
        return id;
    }

    private UUID item(String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,?,?,'PRODUCT','قطعة',115.00,true)", id, name, PRINTING);
        return id;
    }

    private UUID order(UUID createdBy, String customer, String phone, int discountPct,
            UUID... items) {
        UUID id = UUID.randomUUID();
        int before = 115 * items.length;
        int discount = before * discountPct / 100;
        int gross = before - discount;
        int net = (discountPct == 10 ? 90 : 100) * items.length;
        int vat = gross - net;
        transactions.executeWithoutResult(ignored -> {
            jdbc.update("INSERT INTO sales_order(id,number_value,created_by,customer_name,"
                    + "customer_phone,pricing_mode,discount_pct,total_before_discount,"
                    + "discount_amount,net_amount,vat_amount,gross_total,created_at,updated_at) "
                    + "VALUES (?,nextval('order_number_seq'),?,? ,?,'CATALOG',?,?,?,?,?,? ,"
                    + "CAST('2026-09-15T10:00:00Z' AS timestamptz),CURRENT_TIMESTAMP)",
                    id, createdBy, customer, phone, discountPct, before, discount,
                    net, vat, gross);
            for (int n = 0; n < items.length; n++) {
                jdbc.update("INSERT INTO order_line(id,order_id,position,catalog_item_id,"
                        + "category_id,category_code_snapshot,category_name_snapshot,kind_snapshot,"
                        + "name_snapshot,unit_snapshot,catalog_price_gross_snapshot,"
                        + "applied_unit_price_gross,quantity,vat_rate_pct,gross_before_discount,"
                        + "discount_amount,net_amount,vat_amount,gross_after_discount,"
                        + "catalog_version_snapshot) VALUES (?,?,?,?,?,'PRINTING','الطباعة',"
                        + "'PRODUCT','صنف اختباري','قطعة',115.00,115.00,1.000,15,115.00,"
                        + "?,?,?,?,0)", UUID.randomUUID(), id, n + 1,
                        items[n], PRINTING, discountPct == 10 ? 11.50 : 0.00,
                        discountPct == 10 ? 90.00 : 100.00,
                        discountPct == 10 ? 13.50 : 15.00,
                        discountPct == 10 ? 103.50 : 115.00);
            }
        });
        return id;
    }

    private void actor(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }

    private String key() { return "report-position-" + UUID.randomUUID(); }
}

package com.rowad.reporting;

import com.rowad.reporting.ReportPeriodResolver.DateBasis;
import com.rowad.testing.DisposableDatabaseGuard;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class ReportReadIntegrationTests {
    private static final UUID PRINTING =
            UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String SCHEMA = "rowad_report_read_"
            + UUID.randomUUID().toString().replace("-", "");
    private static final LocalDate SEPTEMBER_30 = LocalDate.of(2026, 9, 30);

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
    @Autowired private ReportPeriodResolver periods;
    @Autowired private ReportReadService reports;
    @Autowired private ReportRegistry registry;
    @Autowired private TaskOverviewQuery taskOverviewQuery;
    @Autowired private TechnicianActivityQuery technicianActivityQuery;
    @Autowired private ProductServiceQuery productServiceQuery;
    @Autowired private InternalVatQuery internalVatQuery;
    @Autowired private TransactionTemplate transactions;
    private UUID creator;
    private UUID itemA;
    private UUID itemB;

    @BeforeEach void setup() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        creator = UUID.randomUUID();
        String username = "report" + creator.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,?, 'test',false)",
                creator, username, username, "مستخدم تقرير");
        itemA = item("صنف أول");
        itemB = item("صنف ثان");
    }

    @Test void wholeOrderAndMatchingLinesRemainDistinctAtMidnightAndAfterCategoryRename() {
        UUID beforeMidnight = order("2026-09-30T20:59:59.999999Z", itemA, itemB);
        order("2026-09-30T21:00:00Z", itemA, itemB);
        UUID invoice = UUID.randomUUID();
        transactions.executeWithoutResult(ignored -> {
            jdbc.update("INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,"
                    + "snapshot_json,snapshot_html,template_version) VALUES (?,?,"
                    + "nextval('invoice_number_seq'),?,CAST(? AS timestamptz),"
                    + "CAST('{}' AS jsonb),'لقطة تقرير','test-v1')", invoice,
                    beforeMidnight, creator, "2026-09-30T21:00:00Z");
            jdbc.update("UPDATE sales_order SET invoice_id=?,version=version+1 WHERE id=?",
                    invoice, beforeMidnight);
        });
        jdbc.update("UPDATE catalog_category SET name_ar='اسم الفئة الجديد',"
                + "version=version+1 WHERE id=?", PRINTING);

        var register = reports.orderRegister(periods.resolve(ReportType.ORDER_REGISTER,
                DateBasis.CREATION, SEPTEMBER_30, SEPTEMBER_30), itemA, null, null);
        assertEquals(1, register.rows().size());
        assertEquals(beforeMidnight, register.rows().getFirst().id());
        assertEquals(new BigDecimal("230.00"), register.totals().gross());
        assertEquals(new BigDecimal("200.00"), register.totals().net());

        var products = reports.products(periods.resolve(ReportType.PRODUCTS_AND_SERVICES,
                DateBasis.CREATION, SEPTEMBER_30, SEPTEMBER_30), itemA,
                PRINTING, null, null);
        assertEquals(1, products.rows().size());
        assertEquals("الطباعة", products.rows().getFirst().categoryNameAr());
        assertEquals(new BigDecimal("115.00"), products.totals().gross());
        assertEquals(new BigDecimal("1.000"), products.rows().getFirst().quantity());
        assertEquals(products.rows().getFirst().grossAmount(), products.totals().gross());

        var issueSeptember = reports.products(periods.resolve(
                ReportType.PRODUCTS_AND_SERVICES, DateBasis.ISSUE,
                SEPTEMBER_30, SEPTEMBER_30), itemA, null, null, null);
        var issueOctober = reports.products(periods.resolve(
                ReportType.PRODUCTS_AND_SERVICES, DateBasis.ISSUE,
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 1)),
                itemA, null, null, null);
        assertEquals(0, issueSeptember.rows().size());
        assertEquals(new BigDecimal("115.00"), issueOctober.totals().gross());

        var october = reports.orderRegister(periods.resolve(ReportType.ORDER_REGISTER,
                DateBasis.CREATION, LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 1)), itemA, null, null);
        assertEquals(1, october.rows().size());
        assertNotEquals(beforeMidnight, october.rows().getFirst().id());
    }

    @Test void productLinesAndInternalVatKeepOriginalIssueApartFromRefundEvents() {
        UUID refundedOrder = order("2026-09-30T10:00:00Z", itemA, itemB);
        UUID pendingIssued = order("2026-09-30T11:00:00Z", itemA, itemB);
        jdbc.update("UPDATE order_line SET unit_snapshot='متر' WHERE catalog_item_id=? "
                + "AND order_id IN (?,?)", itemB, refundedOrder, pendingIssued);
        issue(refundedOrder, "2026-09-30T12:00:00Z");
        issue(pendingIssued, "2026-09-30T13:00:00Z");
        UUID invoiceId = jdbc.queryForObject("SELECT invoice_id FROM sales_order WHERE id=?",
                UUID.class, refundedOrder);
        UUID payment = UUID.randomUUID();
        transactions.executeWithoutResult(ignored -> {
            jdbc.update("INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,"
                    + "net_amount,vat_amount,gross_amount) VALUES (?,?,?,"
                    + "CAST(? AS timestamptz),200.00,30.00,230.00)", payment,
                    refundedOrder, creator, "2026-09-30T14:00:00Z");
            jdbc.update("INSERT INTO receipt(id,payment_id,order_id,invoice_id,number_value,"
                    + "issued_by,issued_at,snapshot_json,snapshot_html,template_version) "
                    + "VALUES (?,?,?,?,nextval('receipt_number_seq'),?,"
                    + "CAST(? AS timestamptz),CAST('{}' AS jsonb),'لقطة إيصال','test-v1')",
                    UUID.randomUUID(), payment, refundedOrder, invoiceId, creator,
                    "2026-09-30T14:01:00Z");
            jdbc.update("UPDATE sales_order SET status='PAID',version=version+1 "
                    + "WHERE id=?", refundedOrder);
        });
        transactions.executeWithoutResult(ignored -> {
            jdbc.update("INSERT INTO order_refund(id,order_id,payment_id,confirmed_by,"
                    + "refunded_at,net_amount,vat_amount,gross_amount) VALUES (?,?,?,?,"
                    + "CAST(? AS timestamptz),200.00,30.00,230.00)", UUID.randomUUID(),
                    refundedOrder, payment, creator, "2026-10-01T10:00:00Z");
            jdbc.update("UPDATE sales_order SET status='REFUNDED',version=version+1 "
                    + "WHERE id=?", refundedOrder);
        });

        var productDef = registry.require("products-services");
        var productFilter = ReportFilter.parse(productDef, java.util.Map.of(
                "dateBasis", "issue", "from", "2026-09-30", "to", "2026-09-30"));
        var products = productServiceQuery.read(productDef, productFilter,
                periods.resolve(productDef, productFilter));
        assertEquals("460.00", products.totals().get("gross"));
        assertEquals("400.00", products.totals().get("net"));
        assertEquals("60.00", products.totals().get("vat"));
        assertEquals(java.util.Map.of("قطعة", "2.000", "متر", "2.000"),
                products.totals().get("quantityByUnit"));
        var matching = ReportFilter.parse(productDef, java.util.Map.of(
                "itemId", itemA.toString(), "dateBasis", "issue",
                "from", "2026-09-30", "to", "2026-09-30"));
        var onlyA = productServiceQuery.read(productDef, matching,
                periods.resolve(productDef, matching));
        assertEquals("230.00", onlyA.totals().get("gross"));
        assertEquals(1, onlyA.totalElements());
        assertEquals("230.00", onlyA.rows().getFirst().get("gross"));
        var scoped = ReportFilter.parse(productDef, java.util.Map.of(
                "categoryId", PRINTING.toString(), "creatorId", creator.toString(),
                "status", "REFUNDED", "dateBasis", "creation",
                "from", "2026-09-30", "to", "2026-09-30"));
        assertEquals("230.00", productServiceQuery.read(productDef, scoped,
                periods.resolve(productDef, scoped)).totals().get("gross"));

        var vatDef = registry.require("internal-vat");
        assertThrows(com.rowad.shared.validation.ApiInputException.class,
                () -> ReportFilter.parse(vatDef, java.util.Map.of()));
        var issueFilter = ReportFilter.parse(vatDef, java.util.Map.of(
                "dateBasis", "issue", "from", "2026-09-30", "to", "2026-09-30"));
        var issue = internalVatQuery.read(vatDef, issueFilter,
                periods.resolve(vatDef, issueFilter));
        assertEquals("400.00", issue.totals().get("issuedNet"));
        assertEquals("60.00", issue.totals().get("issuedVat"));
        assertEquals("200.00", issue.totals().get("paidNet"));
        assertEquals("30.00", issue.totals().get("paidVat"));
        assertEquals("200.00", issue.totals().get("refundedNet"));
        assertEquals("30.00", issue.totals().get("refundedVat"));
        assertEquals("200.00", issue.totals().get("currentIssuedNet"));
        assertEquals("30.00", issue.totals().get("currentIssuedVat"));
        var septemberEvents = vat(vatDef, "2026-09-30");
        assertEquals("200.00", septemberEvents.totals().get("issuedNet"));
        assertEquals("200.00", septemberEvents.totals().get("paidNet"));
        assertEquals("0.00", septemberEvents.totals().get("refundedNet"));
        assertEquals("0.00", septemberEvents.totals().get("currentIssuedNet"));
        var octoberEvents = vat(vatDef, "2026-10-01");
        assertEquals("200.00", octoberEvents.totals().get("issuedNet"));
        assertEquals("0.00", octoberEvents.totals().get("paidNet"));
        assertEquals("200.00", octoberEvents.totals().get("refundedNet"));
        assertEquals("0.00", octoberEvents.totals().get("currentIssuedNet"));
        assertEquals(2L, issue.totals().get("issuedCount"));
        assertEquals(1L, octoberEvents.totals().get("refundedCount"));
    }

    private ReportResult vat(ReportRegistry.Definition definition, String day) {
        var filter = ReportFilter.parse(definition, java.util.Map.of(
                "dateBasis", "event", "from", day, "to", day));
        return internalVatQuery.read(definition, filter, periods.resolve(definition, filter));
    }

    private void issue(UUID order, String when) {
        transactions.executeWithoutResult(ignored -> {
            UUID invoice = UUID.randomUUID();
            jdbc.update("INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,"
                    + "snapshot_json,snapshot_html,template_version) VALUES (?,?,"
                    + "nextval('invoice_number_seq'),?,CAST(? AS timestamptz),"
                    + "CAST('{}' AS jsonb),'لقطة فاتورة','test-v1')",
                    invoice, order, creator, when);
            jdbc.update("UPDATE sales_order SET invoice_id=?,version=version+1 "
                    + "WHERE id=?", invoice, order);
        });
    }

    @Test void taskWithTwoOptionsContributesOnlyOneOverviewRow() {
        UUID task = UUID.randomUUID();
        UUID file = UUID.randomUUID();
        transactions.executeWithoutResult(ignored -> {
            jdbc.update("INSERT INTO production_task(id,number_value,created_by,title,"
                    + "created_at,updated_at) VALUES (?,nextval('task_number_seq'),?,"
                    + "'مهمة اختبار',CAST(? AS timestamptz),CAST(? AS timestamptz))",
                    task, creator, "2026-09-30T20:59:59Z", "2026-09-30T20:59:59Z");
            jdbc.update("INSERT INTO file_object(id,storage_key,original_name,byte_size,"
                    + "mime_classification,sha256,uploader_id,verified_at) VALUES "
                    + "(?,?,'design.pdf',100,'application/pdf',?,?,CURRENT_TIMESTAMP)",
                    file, UUID.randomUUID(), "a".repeat(64), creator);
            jdbc.update("INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position) "
                    + "VALUES (?,?,?,'DESIGN',1)", task, file, creator);
            jdbc.update("INSERT INTO task_application_option(task_id,option_code,label_snapshot) "
                    + "SELECT ?,code,name_ar FROM application_option "
                    + "WHERE code IN ('CLEAR_ACRYLIC','METAL_BOARD')", task);
        });
        var period = periods.resolve(ReportType.TASK_OVERVIEW,
                DateBasis.CREATION, SEPTEMBER_30, SEPTEMBER_30);
        var all = reports.taskOverview(period, null, null, null, null);
        var matching = reports.taskOverview(period, null, null, null, "METAL_BOARD");
        assertEquals(1, all.distinctTaskCount());
        assertEquals(1, matching.distinctTaskCount());
        assertEquals(task, matching.rows().getFirst().id());
        assertEquals(0, reports.taskOverview(period, null, null, null,
                "VINYL_BOARD").distinctTaskCount());
    }

    @Test void taskReportsKeepDistinctOptionsAndActualWorkflowDurations() {
        UUID technicianA = user("فني أول");
        UUID technicianB = user("فني ثان");
        task(technicianA, "COMPLETED", "09:00:00", "10:00:00", "10:30:00",
                null, "CLEAR_ACRYLIC", "METAL_BOARD");
        task(technicianA, "FAILED", "09:00:00", "09:30:00", "10:30:00",
                "تعذر التركيب", "METAL_BOARD");
        task(technicianB, "IN_PROGRESS", "11:00:00", "11:15:00", null,
                null, "CLEAR_ACRYLIC");
        task(null, "CREATED", "12:00:00", null, null,
                null, "CLEAR_ACRYLIC");
        task(technicianA, "COMPLETED", "13:00:00", "13:15:00", "15:15:00",
                null, "CLEAR_ACRYLIC", "METAL_BOARD");

        var overviewDef = registry.require("task-overview");
        var allFilter = ReportFilter.parse(overviewDef, java.util.Map.of(
                "creatorId", creator.toString(), "from", SEPTEMBER_30.toString(),
                "to", SEPTEMBER_30.toString()));
        var all = taskOverviewQuery.read(overviewDef, allFilter,
                periods.resolve(overviewDef, allFilter));
        assertEquals(5, all.totalElements());
        assertEquals(5, all.totals().get("distinctTaskCount"));
        assertEquals(1L, all.totals().get("createdCount"));
        assertEquals(1L, all.totals().get("inProgressCount"));
        assertEquals(2L, all.totals().get("completedCount"));
        assertEquals(1L, all.totals().get("failedCount"));
        @SuppressWarnings("unchecked")
        var optionGroups = (java.util.List<java.util.Map<String, Object>>) all.totals().get("byOption");
        assertEquals(7L, optionGroups.stream().mapToLong(group -> (long) group.get("count")).sum());
        assertEquals(false, all.totals().get("optionGroupsAdditive"));
        var active = all.rows().stream().filter(row -> row.get("status").equals("IN_PROGRESS"))
                .findFirst().orElseThrow();
        assertEquals("900.00", active.get("queueWaitSeconds"));
        assertNull(active.get("executionSeconds"));
        var completed = all.rows().stream().filter(row -> row.get("status").equals("COMPLETED")
                && row.get("queueWaitSeconds").equals("3600.00")).findFirst().orElseThrow();
        assertEquals("3600.00", completed.get("queueWaitSeconds"));
        assertEquals("1800.00", completed.get("executionSeconds"));
        assertTrue(all.rows().stream().anyMatch(row -> row.get("status").equals("COMPLETED")
                && "7200.00".equals(row.get("executionSeconds"))));
        var optionFilter = ReportFilter.parse(overviewDef, java.util.Map.of(
                "creatorId", creator.toString(), "option", "METAL_BOARD"));
        assertEquals(3, taskOverviewQuery.read(overviewDef, optionFilter,
                periods.resolve(overviewDef, optionFilter)).totalElements());
        var finishFilter = ReportFilter.parse(overviewDef, java.util.Map.of(
                "creatorId", creator.toString(), "dateBasis", "finish"));
        assertEquals(3, taskOverviewQuery.read(overviewDef, finishFilter,
                periods.resolve(overviewDef, finishFilter)).totalElements());

        var technicianDef = registry.require("technician-activity");
        var technicianFilter = ReportFilter.parse(technicianDef, java.util.Map.of());
        var technicians = technicianActivityQuery.read(technicianDef, technicianFilter,
                periods.resolve(technicianDef, technicianFilter));
        assertEquals(2, technicians.totalElements());
        assertEquals(4L, technicians.totals().get("startedCount"));
        assertEquals(1L, technicians.totals().get("activeCount"));
        var first = technicians.rows().stream().filter(row ->
                row.get("technicianId").equals(technicianA.toString())).findFirst().orElseThrow();
        assertEquals(3L, first.get("startedCount"));
        assertEquals(2L, first.get("completedCount"));
        assertEquals(1L, first.get("failedCount"));
        assertEquals("2100.00", first.get("meanQueueWait"));
        assertEquals("4200.00", first.get("meanDuration"));
        assertEquals("3600.00", first.get("medianDuration"));
        var second = technicians.rows().stream().filter(row ->
                row.get("technicianId").equals(technicianB.toString())).findFirst().orElseThrow();
        assertEquals(1L, second.get("activeCount"));
        assertNull(second.get("meanDuration"));
        assertNull(second.get("medianDuration"));
        var noMatch = ReportFilter.parse(technicianDef, java.util.Map.of(
                "technicianId", UUID.randomUUID().toString()));
        var empty = technicianActivityQuery.read(technicianDef, noMatch,
                periods.resolve(technicianDef, noMatch));
        assertEquals(0, empty.totalElements());
        assertEquals(0L, empty.totals().get("startedCount"));
        var finished = ReportFilter.parse(technicianDef, java.util.Map.of("dateBasis", "finish"));
        assertEquals(3L, technicianActivityQuery.read(technicianDef, finished,
                periods.resolve(technicianDef, finished)).totals().get("startedCount"));
        var failedOnly = ReportFilter.parse(technicianDef, java.util.Map.of("outcome", "FAILED"));
        assertEquals(1L, technicianActivityQuery.read(technicianDef, failedOnly,
                periods.resolve(technicianDef, failedOnly)).totals().get("failedCount"));
    }

    private UUID user(String name) {
        UUID id = UUID.randomUUID();
        String username = "reporttech" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,?, 'test',false)",
                id, username, username, name);
        return id;
    }

    private void task(UUID technician, String status, String created, String started,
            String ended, String reason, String... options) {
        UUID task = UUID.randomUUID();
        UUID file = UUID.randomUUID();
        String day = "2026-09-30T";
        transactions.executeWithoutResult(ignored -> {
            jdbc.update("INSERT INTO production_task(id,number_value,created_by,title,"
                    + "created_at,updated_at) VALUES (?,nextval('task_number_seq'),?,"
                    + "'مهمة تقرير',CAST(? AS timestamptz),CAST(? AS timestamptz))",
                    task, creator, day + created + "Z", day + created + "Z");
            jdbc.update("INSERT INTO file_object(id,storage_key,original_name,byte_size,"
                    + "mime_classification,sha256,uploader_id,verified_at) VALUES "
                    + "(?,?,'design.pdf',100,'application/pdf',?,?,CURRENT_TIMESTAMP)",
                    file, UUID.randomUUID(), "b".repeat(64), creator);
            jdbc.update("INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position) "
                    + "VALUES (?,?,?,'DESIGN',1)", task, file, creator);
            for (String option : options) jdbc.update("INSERT INTO task_application_option"
                    + "(task_id,option_code,label_snapshot) SELECT ?,code,name_ar "
                    + "FROM application_option WHERE code=?", task, option);
            if (started != null) jdbc.update("UPDATE production_task SET status='IN_PROGRESS',"
                    + "assigned_technician_id=?,started_at=CAST(? AS timestamptz),"
                    + "updated_at=CAST(? AS timestamptz) WHERE id=?", technician,
                    day + started + "Z", day + started + "Z", task);
            if (ended != null) jdbc.update("UPDATE production_task SET status=?,"
                    + "ended_at=CAST(? AS timestamptz),failure_reason=?,"
                    + "updated_at=CAST(? AS timestamptz) WHERE id=?", status,
                    day + ended + "Z", reason, day + ended + "Z", task);
        });
    }

    private UUID item(String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,"
                + "active) VALUES (?,?,?,'PRODUCT','قطعة',115.00,true)", id, name, PRINTING);
        return id;
    }

    private UUID order(String createdAt, UUID first, UUID second) {
        UUID id = UUID.randomUUID();
        transactions.executeWithoutResult(ignored -> {
            jdbc.update("INSERT INTO sales_order(id,number_value,created_by,pricing_mode,"
                    + "discount_pct,total_before_discount,discount_amount,net_amount,vat_amount,"
                    + "gross_total,created_at,updated_at) VALUES (?,nextval('order_number_seq'),?,"
                    + "'CATALOG',0,230.00,0.00,200.00,30.00,230.00,"
                    + "CAST(? AS timestamptz),CAST(? AS timestamptz))",
                    id, creator, createdAt, createdAt);
            line(id, 1, first, "صنف أول");
            line(id, 2, second, "صنف ثان");
        });
        return id;
    }

    private void line(UUID order, int position, UUID item, String name) {
        jdbc.update("INSERT INTO order_line(id,order_id,position,catalog_item_id,"
                + "category_id,category_code_snapshot,category_name_snapshot,kind_snapshot,"
                + "name_snapshot,unit_snapshot,catalog_price_gross_snapshot,"
                + "applied_unit_price_gross,quantity,vat_rate_pct,gross_before_discount,"
                + "discount_amount,net_amount,vat_amount,gross_after_discount,"
                + "catalog_version_snapshot) VALUES (?,?,?,?,?,'PRINTING','الطباعة',"
                + "'PRODUCT',?,'قطعة',115.00,115.00,1.000,15,115.00,0.00,100.00,"
                + "15.00,115.00,0)", UUID.randomUUID(), order, position, item,
                PRINTING, name);
    }
}

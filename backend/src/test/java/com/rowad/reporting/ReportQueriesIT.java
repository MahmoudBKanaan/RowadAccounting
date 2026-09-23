package com.rowad.reporting;

import com.rowad.identity.SessionActor;
import com.rowad.documents.render.LocalPdfRenderer;
import com.rowad.shared.commands.CommandResult;
import com.rowad.shared.validation.ApiInputException;
import com.rowad.testing.DisposableDatabaseGuard;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import javax.sql.DataSource;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** One disposable fixture reconciles all eight authorized report families. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ReportQueriesIT {
    private static final UUID PRINTING =
            UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String SCHEMA = "rowad_report_matrix_"
            + UUID.randomUUID().toString().replace("-", "");

    @DynamicPropertySource
    static void isolatedDisposableSchema(DynamicPropertyRegistry registry) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        String base = System.getenv("ROWAD_DB_URL");
        try (Connection admin = DriverManager.getConnection(base,
                System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
             Statement sql = admin.createStatement()) {
            sql.execute("CREATE SCHEMA " + SCHEMA);
            sql.execute("GRANT USAGE ON SCHEMA " + SCHEMA + " TO rowad_runtime");
        }
        String url = base + "?currentSchema=" + SCHEMA;
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.flyway.url", () -> url);
        registry.add("spring.flyway.schemas", () -> SCHEMA);
        registry.add("spring.flyway.default-schema", () -> SCHEMA);
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transactions;
    @Autowired private DataSource dataSource;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private NamedParameterJdbcTemplate named;
    @Autowired private ReportQueryRepository lines;
    @Autowired private TaskReportSource tasks;
    @Autowired private ReportController controller;
    @Autowired private ReportExportService exports;
    @Autowired private ReportDatasetExpiry expiry;
    @Autowired private ReportJobRepository reportJobs;
    @Autowired private ObjectMapper json;
    @Autowired private ReportRegistry registry;
    @TempDir Path exportOutput;
    private UUID creator;
    private UUID otherCreator;
    private UUID cashier;
    private UUID manager;
    private UUID technician;
    private UUID itemA;
    private UUID itemB;
    private UUID refunded;
    private UUID paid;
    private UUID draft;

    @BeforeAll void seed() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        creator = user("EMPLOYEE", "منشئ أول");
        otherCreator = user("EMPLOYEE", "منشئ ثان");
        cashier = user("CASHIER", "أمين الصندوق");
        manager = user("SYSTEM_MANAGER", "مدير التقرير");
        technician = user("TECHNICIAN", "الفني");
        itemA = item("صنف ألف", "قطعة");
        itemB = item("صنف باء", "متر");
        refunded = order(creator, "2026-09-30T20:59:59Z", 0, itemA, itemB);
        paid = order(creator, "2026-09-30T21:00:00Z", 0, itemA);
        draft = order(creator, "2026-09-15T10:00:00Z", 0, itemA, itemB);
        editDiscount(draft);
        order(otherCreator, "2026-09-15T11:00:00Z", 0, itemB);
        issue(refunded, "2026-09-30T20:59:59Z");
        issue(paid, "2026-09-30T21:00:00Z");
        UUID firstPayment = pay(refunded, "2026-09-30T20:59:59Z");
        pay(paid, "2026-09-30T21:00:00Z");
        refund(refunded, firstPayment, "2026-09-30T21:00:00Z");
        task(otherCreator, null, "CREATED", "09:00:00", null, null,
                "CLEAR_ACRYLIC");
        task(creator, technician, "IN_PROGRESS", "09:00:00", "09:15:00", null,
                "CLEAR_ACRYLIC");
        task(creator, technician, "COMPLETED", "09:00:00", "10:00:00", "10:30:00",
                "CLEAR_ACRYLIC", "METAL_BOARD");
        task(creator, technician, "FAILED", "09:00:00", "09:30:00", "10:30:00",
                "METAL_BOARD");
        task(creator, technician, "COMPLETED", "09:00:00", "09:10:00", "11:10:00",
                "CLEAR_ACRYLIC", "METAL_BOARD");
    }

    @BeforeEach void managerSession() { actor(manager); }
    @AfterEach void clearSession() { SecurityContextHolder.clearContext(); }

    @Test void allEightFamiliesReconcileToOneKnownFixture() {
        var register = read("order-register", Map.of("from", "2026-09-15",
                "to", "2026-10-01"));
        assertEquals(4L, register.totalElements());
        assertEquals("667.00", register.totals().get("gross"));
        assertEquals("580.00", register.totals().get("net"));
        assertEquals("87.00", register.totals().get("vat"));
        assertEquals("23.00", register.totals().get("discount"));
        assertEquals(667.00, register.rows().stream()
                .mapToDouble(row -> Double.parseDouble((String) row.get("gross"))).sum(), 0.001);
        var itemOrders = read("order-register", Map.of("itemId", itemA.toString(),
                "from", "2026-09-15", "to", "2026-09-30"));
        assertEquals("437.00", itemOrders.totals().get("gross"));

        var current = read("current-financial-position", Map.of("from", "2026-09-15",
                "to", "2026-10-01"));
        assertEquals(4L, current.totals().get("orderCount"));
        assertEquals("322.00", current.totals().get("pendingBalance"));
        assertEquals("115.00", current.totals().get("currentlyPaid"));
        assertEquals("230.00", current.totals().get("recordedRefunds"));
        assertEquals("437.00", current.totals().get("nonRefundedOrderValue"));
        assertEquals(667.00, current.rows().stream()
                .mapToDouble(row -> Double.parseDouble((String) row.get("gross"))).sum(), 0.001);

        var september = read("payment-refund-activity", Map.of("from", "2026-09-30",
                "to", "2026-09-30"));
        var october = read("payment-refund-activity", Map.of("from", "2026-10-01",
                "to", "2026-10-01"));
        assertEquals("230.00", september.totals().get("netCollections"));
        assertEquals("-115.00", october.totals().get("netCollections"));
        assertEquals(2L, october.totalElements());
        assertTrue(october.rows().stream().anyMatch(row -> "-230.00".equals(row.get("signedGross"))));
        assertEquals(cashier.toString(), september.rows().getFirst().get("actorId"));
        assertEquals(manager.toString(), october.rows().stream()
                .filter(row -> "REFUND".equals(row.get("eventType")))
                .findFirst().orElseThrow().get("actorId"));

        var employee = read("sales-by-employee", Map.of("dateBasis", "creation",
                "from", "2026-09-15", "to", "2026-10-01"));
        assertEquals(2L, employee.totalElements());
        assertEquals(4L, employee.totals().get("orderCount"));
        assertEquals("667.00", employee.totals().get("createdValue"));
        assertEquals("345.00", employee.totals().get("issuedValue"));
        assertEquals("115.00", employee.totals().get("paidValue"));
        assertEquals("322.00", employee.totals().get("pendingValue"));
        assertEquals("230.00", employee.totals().get("refundedValue"));
        assertEquals("23.00", employee.totals().get("discount"));
        assertEquals(1L, read("sales-by-employee", Map.of("creatorId",
                otherCreator.toString(), "from", "2026-09-15", "to", "2026-10-01"))
                .totals().get("orderCount"));

        var products = read("products-services", Map.of("dateBasis", "creation",
                "from", "2026-09-15", "to", "2026-10-01"));
        assertEquals("667.00", products.totals().get("gross"));
        assertEquals("23.00", products.totals().get("discount"));
        var itemLines = read("products-services", Map.of("itemId", itemA.toString(),
                "from", "2026-09-15", "to", "2026-09-30"));
        assertEquals("218.50", itemLines.totals().get("gross"));
        assertEquals(Map.of("قطعة", "2.000"), itemLines.totals().get("quantityByUnit"));

        var issued = read("internal-vat", Map.of("dateBasis", "issue",
                "from", "2026-09-15", "to", "2026-10-01"));
        assertEquals("300.00", issued.totals().get("issuedNet"));
        assertEquals("45.00", issued.totals().get("issuedVat"));
        assertEquals("100.00", issued.totals().get("currentIssuedNet"));
        assertEquals("15.00", issued.totals().get("currentIssuedVat"));
        assertEquals("300.00", issued.totals().get("paidNet"));
        assertEquals("200.00", issued.totals().get("refundedNet"));

        var overview = read("task-overview", Map.of("from", "2026-09-15",
                "to", "2026-09-15"));
        assertEquals(5L, overview.totalElements());
        assertEquals(5, overview.totals().get("distinctTaskCount"));
        assertEquals(1L, overview.totals().get("createdCount"));
        assertEquals(1L, overview.totals().get("inProgressCount"));
        assertEquals(2L, overview.totals().get("completedCount"));
        assertEquals(1L, overview.totals().get("failedCount"));
        assertEquals(false, overview.totals().get("optionGroupsAdditive"));
        assertEquals(7L, groups(overview, "byOption").stream()
                .mapToLong(group -> ((Number) group.get("count")).longValue()).sum());
        assertEquals(3L, read("task-overview", Map.of("option", "METAL_BOARD",
                "from", "2026-09-15", "to", "2026-09-15"))
                .totalElements());

        var technicians = read("technician-activity", Map.of("from", "2026-09-15",
                "to", "2026-09-15"));
        assertEquals(1L, technicians.totalElements());
        assertEquals(4L, technicians.totals().get("startedCount"));
        assertEquals(2L, technicians.totals().get("completedCount"));
        assertEquals(1L, technicians.totals().get("failedCount"));
        assertEquals(1L, technicians.totals().get("activeCount"));
        assertEquals("4200.00", technicians.rows().getFirst().get("meanDuration"));
        assertEquals("3600.00", technicians.rows().getFirst().get("medianDuration"));
    }

    @Test void inclusiveRiyadhBoundariesAndEmptyPeriodsAgreeAcrossFamilies() {
        assertEquals(3L, read("order-register", Map.of("from", "2026-09-01",
                "to", "2026-09-30")).totalElements());
        assertEquals(1L, read("order-register", Map.of("from", "2026-10-01",
                "to", "2026-10-01")).totalElements());
        assertEquals("230.00", read("payment-refund-activity", Map.of("from", "2026-09-30",
                "to", "2026-09-30")).totals().get("grossCollections"));
        assertEquals("230.00", read("payment-refund-activity", Map.of("from", "2026-10-01",
                "to", "2026-10-01")).totals().get("refundOutflow"));
        assertEquals("200.00", read("internal-vat", Map.of("dateBasis", "issue",
                "from", "2026-09-30", "to", "2026-09-30")).totals().get("issuedNet"));
        assertEquals("100.00", read("internal-vat", Map.of("dateBasis", "issue",
                "from", "2026-10-01", "to", "2026-10-01")).totals().get("issuedNet"));
        for (String key : registry.keys()) {
            Map<String, String> empty = key.equals("internal-vat")
                    ? Map.of("dateBasis", "event", "from", "2027-02-01", "to", "2027-02-01")
                    : Map.of("from", "2027-02-01", "to", "2027-02-01");
            ReportResult result = read(key, empty);
            assertTrue(result.rows().isEmpty() || result.rows().stream().allMatch(row ->
                    row.containsKey("count") || row.containsKey("status")), key);
            assertTrue(result.totals().values().stream().filter(Number.class::isInstance)
                    .map(Number.class::cast).allMatch(value -> value.doubleValue() == 0), key);
        }
    }

    @Test void delegatedReadGrantAppliesToEveryFamilyBeforeFilterValidation() {
        SecurityContextHolder.clearContext();
        for (String key : registry.keys()) {
            assertThrows(AuthenticationCredentialsNotFoundException.class,
                    () -> read(key, Map.of("unknown", "value")), key);
        }
        actor(technician);
        for (String key : registry.keys()) {
            assertThrows(AccessDeniedException.class,
                    () -> read(key, Map.of("unknown", "value")), key);
        }
        jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) "
                + "SELECT ?,id,'reports.read' FROM app_role WHERE code='TECHNICIAN'",
                UUID.randomUUID());
        try {
            for (String key : registry.keys()) {
                Map<String, String> raw = key.equals("internal-vat")
                        ? Map.of("dateBasis", "issue") : Map.of();
                assertEquals(key, read(key, raw).type());
            }
        } finally {
            jdbc.update("DELETE FROM role_permission WHERE role_id=(SELECT id FROM app_role "
                    + "WHERE code='TECHNICIAN') AND permission_key='reports.read'");
        }
        for (String key : registry.keys()) {
            assertThrows(AccessDeniedException.class, () -> read(key, Map.of()), key);
        }
    }

    @Test void concurrentPayRefundAndDraftEditCannotMixRowsWithTotals() throws Exception {
        UUID newPaid = order(creator, "2027-01-15T10:00:00Z", 0, itemA);
        var positionDef = registry.require("current-financial-position");
        var positionFilter = ReportFilter.parse(positionDef, Map.of("from", "2027-01-15",
                "to", "2027-01-15"));
        var positionPeriod = new ReportPeriodResolver().resolve(positionDef, positionFilter);
        final UUID[] payment = new UUID[1];
        ReportResult beforePay = pausedRead(clock -> new CurrentFinancialPositionQuery(named, clock)
                .read(positionDef, positionFilter, positionPeriod),
                () -> payment[0] = pay(newPaid, "2027-01-15T11:00:00Z"));
        assertEquals("115.00", beforePay.totals().get("pendingBalance"));
        assertEquals("0.00", beforePay.totals().get("currentlyPaid"));
        assertEquals("115.00", beforePay.rows().stream()
                .filter(row -> "PENDING_PAYMENT".equals(row.get("status")))
                .findFirst().orElseThrow().get("gross"));
        assertEquals("115.00", read("current-financial-position", Map.of(
                "from", "2027-01-15", "to", "2027-01-15"))
                .totals().get("currentlyPaid"));

        var activityDef = registry.require("payment-refund-activity");
        var activityFilter = ReportFilter.parse(activityDef, Map.of("from", "2027-01-15",
                "to", "2027-01-15", "orderId", newPaid.toString()));
        var activityPeriod = new ReportPeriodResolver().resolve(activityDef, activityFilter);
        ReportResult beforeRefund = pausedRead(clock -> new PaymentRefundActivityQuery(named, clock)
                .read(activityDef, activityFilter, activityPeriod),
                () -> refund(newPaid, payment[0], "2027-01-15T12:00:00Z"));
        assertEquals(1L, beforeRefund.totalElements());
        assertEquals("115.00", beforeRefund.totals().get("netCollections"));
        assertEquals("115.00", beforeRefund.rows().getFirst().get("signedGross"));
        assertEquals("0.00", read("payment-refund-activity", Map.of("from", "2027-01-15",
                "to", "2027-01-15", "orderId", newPaid.toString()))
                .totals().get("netCollections"));

        UUID editable = order(creator, "2027-01-16T10:00:00Z", 0, itemA);
        var registerDef = registry.require("order-register");
        var registerFilter = ReportFilter.parse(registerDef, Map.of("from", "2027-01-16",
                "to", "2027-01-16"));
        var registerPeriod = new ReportPeriodResolver().resolve(registerDef, registerFilter);
        ReportResult beforeEdit = pausedRead(clock -> new OrderRegisterQuery(named, clock)
                .read(registerDef, registerFilter, registerPeriod), () -> editQuantity(editable));
        assertEquals("115.00", beforeEdit.totals().get("gross"));
        assertEquals("115.00", beforeEdit.rows().getFirst().get("gross"));
        assertEquals("230.00", read("order-register", Map.of("from", "2027-01-16",
                "to", "2027-01-16")).totals().get("gross"));

        UUID secondEditable = order(creator, "2027-01-17T10:00:00Z", 0, itemA);
        var productDef = registry.require("products-services");
        var productFilter = ReportFilter.parse(productDef, Map.of("from", "2027-01-17",
                "to", "2027-01-17", "itemId", itemA.toString()));
        var productPeriod = new ReportPeriodResolver().resolve(productDef, productFilter);
        ReportResult beforeLineEdit = pausedRead(clock -> new ProductServiceQuery(lines, clock)
                .read(productDef, productFilter, productPeriod),
                () -> editQuantity(secondEditable));
        assertEquals("115.00", beforeLineEdit.totals().get("gross"));
        assertEquals("115.00", beforeLineEdit.rows().getFirst().get("gross"));
        assertEquals("230.00", read("products-services", Map.of("from", "2027-01-17",
                "to", "2027-01-17", "itemId", itemA.toString()))
                .totals().get("gross"));

        UUID employeeOrder = order(creator, "2027-01-18T10:00:00Z", 0, itemA);
        var employeeDef = registry.require("sales-by-employee");
        var employeeFilter = ReportFilter.parse(employeeDef, Map.of("from", "2027-01-18",
                "to", "2027-01-18", "creatorId", creator.toString()));
        var employeePeriod = new ReportPeriodResolver().resolve(employeeDef, employeeFilter);
        ReportResult beforeEmployeePay = pausedRead(clock -> new EmployeeSalesQuery(named, clock)
                .read(employeeDef, employeeFilter, employeePeriod),
                () -> pay(employeeOrder, "2027-01-18T11:00:00Z"));
        assertEquals("115.00", beforeEmployeePay.totals().get("pendingValue"));
        assertEquals("115.00", beforeEmployeePay.rows().getFirst().get("pendingValue"));
        assertEquals("0.00", beforeEmployeePay.totals().get("paidValue"));
        assertEquals("115.00", read("sales-by-employee", Map.of("from", "2027-01-18",
                "to", "2027-01-18", "creatorId", creator.toString()))
                .totals().get("paidValue"));

        UUID vatOrder = order(creator, "2027-01-19T10:00:00Z", 0, itemA);
        issue(vatOrder, "2027-01-19T10:30:00Z");
        UUID vatPayment = pay(vatOrder, "2027-01-19T11:00:00Z");
        var vatDef = registry.require("internal-vat");
        var vatFilter = ReportFilter.parse(vatDef, Map.of("dateBasis", "issue",
                "from", "2027-01-19", "to", "2027-01-19"));
        var vatPeriod = new ReportPeriodResolver().resolve(vatDef, vatFilter);
        ReportResult beforeVatRefund = pausedRead(clock -> new InternalVatQuery(named, clock)
                .read(vatDef, vatFilter, vatPeriod),
                () -> refund(vatOrder, vatPayment, "2027-01-19T12:00:00Z"));
        assertEquals("15.00", beforeVatRefund.totals().get("issuedVat"));
        assertEquals("15.00", beforeVatRefund.totals().get("currentIssuedVat"));
        assertEquals("0.00", beforeVatRefund.totals().get("refundedVat"));
        assertEquals("15.00", beforeVatRefund.rows().stream()
                .filter(row -> "CURRENT_NON_REFUNDED".equals(row.get("source")))
                .findFirst().orElseThrow().get("vat"));
        assertEquals("0.00", read("internal-vat", Map.of("dateBasis", "issue",
                "from", "2027-01-19", "to", "2027-01-19"))
                .totals().get("currentIssuedVat"));

        UUID createdTask = taskAt("2027-01-20T", creator, null, "CREATED",
                "09:00:00", null, null, "CLEAR_ACRYLIC");
        var overviewDef = registry.require("task-overview");
        var overviewFilter = ReportFilter.parse(overviewDef, Map.of("from", "2027-01-20",
                "to", "2027-01-20"));
        var overviewPeriod = new ReportPeriodResolver().resolve(overviewDef, overviewFilter);
        ReportResult beforeClaim = pausedRead(clock -> new TaskOverviewQuery(tasks, clock)
                .read(overviewDef, overviewFilter, overviewPeriod), () ->
                jdbc.update("UPDATE production_task SET status='IN_PROGRESS',"
                        + "assigned_technician_id=?,started_at='2027-01-20T09:15:00Z',"
                        + "updated_at='2027-01-20T09:15:00Z' WHERE id=?", technician, createdTask));
        assertEquals(1L, beforeClaim.totals().get("createdCount"));
        assertEquals("CREATED", beforeClaim.rows().getFirst().get("status"));
        assertEquals(1L, read("task-overview", Map.of("from", "2027-01-20",
                "to", "2027-01-20")).totals().get("inProgressCount"));

        UUID activeTask = taskAt("2027-01-21T", creator, technician, "IN_PROGRESS",
                "09:00:00", "09:15:00", null, "METAL_BOARD");
        var techDef = registry.require("technician-activity");
        var techFilter = ReportFilter.parse(techDef, Map.of("from", "2027-01-21",
                "to", "2027-01-21", "technicianId", technician.toString()));
        var techPeriod = new ReportPeriodResolver().resolve(techDef, techFilter);
        ReportResult beforeComplete = pausedRead(clock -> new TechnicianActivityQuery(tasks, clock)
                .read(techDef, techFilter, techPeriod), () ->
                jdbc.update("UPDATE production_task SET status='COMPLETED',"
                        + "ended_at='2027-01-21T10:15:00Z',"
                        + "updated_at='2027-01-21T10:15:00Z' WHERE id=?", activeTask));
        assertEquals(1L, beforeComplete.totals().get("activeCount"));
        assertEquals(1L, beforeComplete.rows().getFirst().get("activeCount"));
        assertEquals(0L, beforeComplete.totals().get("completedCount"));
        assertEquals(1L, read("technician-activity", Map.of("from", "2027-01-21",
                "to", "2027-01-21", "technicianId", technician.toString()))
                .totals().get("completedCount"));
    }

    @Test void everyReportReadJoinsAnExportSnapshotOrStartsItsOwn() throws Exception {
        for (Class<?> query : List.of(OrderRegisterQuery.class,
                CurrentFinancialPositionQuery.class, PaymentRefundActivityQuery.class,
                EmployeeSalesQuery.class, ProductServiceQuery.class, InternalVatQuery.class,
                TaskOverviewQuery.class, TechnicianActivityQuery.class)) {
            Transactional annotation = query.getMethod("read", ReportRegistry.Definition.class,
                    ReportFilter.class, ReportPeriodResolver.Period.class)
                    .getAnnotation(Transactional.class);
            assertNotNull(annotation, query.getSimpleName());
            assertEquals(Isolation.REPEATABLE_READ, annotation.isolation(), query.getSimpleName());
            assertEquals(Propagation.REQUIRED, annotation.propagation(), query.getSimpleName());
            assertTrue(annotation.readOnly(), query.getSimpleName());
        }
    }

    @Test void queuedExportsKeepFullSavedRowsAfterDraftAndRefundChanges() {
        UUID editable = order(creator, "2027-01-22T10:00:00Z", 0, itemA);
        Map<String, String> draftFilter = Map.of("from", "2027-01-22",
                "to", "2027-01-22", "itemId", itemA.toString());
        CommandResult draftJob = exports.create("order-register", draftFilter,
                UUID.randomUUID().toString());
        assertEquals(202, draftJob.statusCode());
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT state FROM report_job WHERE id=?", String.class, draftJob.resourceId()));
        assertEquals(manager, jdbc.queryForObject(
                "SELECT requester_id FROM report_job WHERE id=?", UUID.class,
                draftJob.resourceId()));
        assertEquals("creation", jsonMap(jdbc.queryForObject(
                "SELECT filters_json::text FROM report_job WHERE id=?", String.class,
                draftJob.resourceId())).get("dateBasis"));
        editQuantity(editable);
        assertEquals("115.00", jsonMap(jdbc.queryForObject(
                "SELECT manifest_json::text FROM report_job_dataset WHERE job_id=?",
                String.class, draftJob.resourceId())).get("totals") instanceof Map<?, ?> totals
                ? totals.get("gross") : null);
        assertEquals("115.00", firstSavedRow(draftJob.resourceId()).get("gross"));
        assertEquals("230.00", read("order-register", draftFilter).totals().get("gross"));

        UUID refundable = order(creator, "2027-01-23T10:00:00Z", 0, itemA);
        UUID payment = pay(refundable, "2027-01-23T11:00:00Z");
        Map<String, String> eventFilter = Map.of("dateBasis", "event",
                "from", "2027-01-23", "to", "2027-01-23",
                "orderId", refundable.toString());
        CommandResult eventJob = exports.create("payment-refund-activity", eventFilter,
                UUID.randomUUID().toString());
        refund(refundable, payment, "2027-01-23T12:00:00Z");
        Map<String, Object> eventManifest = jsonMap(jdbc.queryForObject(
                "SELECT manifest_json::text FROM report_job_dataset WHERE job_id=?",
                String.class, eventJob.resourceId()));
        assertEquals("115.00", ((Map<?, ?>) eventManifest.get("totals")).get("netCollections"));
        assertEquals("115.00", firstSavedRow(eventJob.resourceId()).get("signedGross"));
        assertEquals("0.00", read("payment-refund-activity", eventFilter)
                .totals().get("netCollections"));
        assertEquals(1L, jdbc.queryForObject(
                "SELECT row_count FROM report_job_dataset WHERE job_id=?", Long.class,
                eventJob.resourceId()));

        List<String> rendered = new ArrayList<>();
        LocalPdfRenderer renderer = mock(LocalPdfRenderer.class);
        when(renderer.renderReportHtml(anyString())).thenAnswer(call -> {
            rendered.add(call.getArgument(0));
            return "%PDF-1.7\nfrozen\n".getBytes(StandardCharsets.US_ASCII);
        });
        ReportPdfWriter writer = new ReportPdfWriter(jdbc, json, registry, renderer);
        assertEquals(1, writer.write(draftJob.resourceId(),
                exportOutput.resolve("draft-before-edit.pdf")).rowCount());
        assertTrue(rendered.getFirst().contains("115.00"));
        assertFalse(rendered.getFirst().contains("230.00"));
        assertEquals(1, writer.write(eventJob.resourceId(),
                exportOutput.resolve("payment-before-refund.pdf")).rowCount());
        assertTrue(rendered.get(1).contains("115.00"));
        assertFalse(rendered.get(1).contains("-115.00"));
    }

    @Test void everyFamilyCanQueueOneBoundedSnapshotAndReplayItsRequest() {
        for (String type : registry.keys()) {
            Map<String, String> filters = type.equals("internal-vat")
                    ? Map.of("dateBasis", "issue", "from", "2026-09-15",
                            "to", "2026-10-01")
                    : Map.of("from", "2026-09-15", "to", "2026-10-01");
            String key = UUID.randomUUID().toString();
            CommandResult first = exports.create(type, filters, key);
            assertEquals(first.resourceId(), exports.create(type, filters, key).resourceId());
            Map<String, Object> saved = jsonMap(jdbc.queryForObject(
                    "SELECT manifest_json::text FROM report_job_dataset WHERE job_id=?",
                    String.class, first.resourceId()));
            assertEquals(type, saved.get("type"));
            assertEquals(read(type, filters).totalElements(),
                    ((Number) saved.get("totalElements")).longValue());
            assertEquals(1L, jdbc.queryForObject(
                    "SELECT count(*) FROM report_job WHERE id=?", Long.class,
                    first.resourceId()));
        }
    }

    @Test void queuedDatasetStoresEveryMatchingRowAcrossPages() {
        for (int index = 0; index < 101; index++)
            order(creator, "2027-01-24T10:00:00Z", 0, itemA);
        CommandResult created = exports.create("order-register", Map.of(
                "from", "2027-01-24", "to", "2027-01-24"),
                UUID.randomUUID().toString());
        Map<String, Object> saved = jsonMap(jdbc.queryForObject(
                "SELECT manifest_json::text FROM report_job_dataset WHERE job_id=?",
                String.class, created.resourceId()));
        assertEquals(101L, ((Number) saved.get("totalElements")).longValue());
        assertEquals("11615.00", ((Map<?, ?>) saved.get("totals")).get("gross"));
        assertEquals(2, jdbc.queryForObject(
                "SELECT part_count FROM report_job_dataset WHERE job_id=?", Integer.class,
                created.resourceId()));
        assertEquals(101L, jdbc.queryForObject(
                "SELECT sum(row_count) FROM report_job_dataset_part WHERE job_id=?",
                Long.class, created.resourceId()));
        assertEquals(100, jdbc.queryForObject("SELECT row_count FROM report_job_dataset_part "
                + "WHERE job_id=? AND part_number=0", Integer.class, created.resourceId()));
        assertEquals(1, jdbc.queryForObject("SELECT row_count FROM report_job_dataset_part "
                + "WHERE job_id=? AND part_number=1", Integer.class, created.resourceId()));
    }

    @Test void exportGrantAndRegistryValidationPrecedeMaterialization() {
        actor(technician);
        assertThrows(AccessDeniedException.class, () -> exports.create(
                "unknown", Map.of("unknown", "value"), UUID.randomUUID().toString()));
        jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) "
                + "SELECT ?,id,'reports.export' FROM app_role WHERE code='TECHNICIAN'",
                UUID.randomUUID());
        try {
            assertThrows(ApiInputException.class, () -> exports.create("internal-vat",
                    Map.of(), UUID.randomUUID().toString()));
            assertThrows(ApiInputException.class, () -> exports.create("order-register",
                    Map.of("page", "2"), UUID.randomUUID().toString()));
            String key = UUID.randomUUID().toString();
            CommandResult delegated = exports.create("internal-vat",
                    Map.of("dateBasis", "issue", "from", "2027-02-01",
                            "to", "2027-02-01"), key);
            assertEquals(202, delegated.statusCode());
            jdbc.update("DELETE FROM role_permission WHERE role_id=(SELECT id FROM app_role "
                    + "WHERE code='TECHNICIAN') AND permission_key='reports.export'");
            assertThrows(AccessDeniedException.class, () -> exports.create("internal-vat",
                    Map.of("dateBasis", "issue", "from", "2027-02-01",
                            "to", "2027-02-01"), key));
        } finally {
            jdbc.update("DELETE FROM role_permission WHERE role_id=(SELECT id FROM app_role "
                    + "WHERE code='TECHNICIAN') AND permission_key='reports.export'");
        }
    }

    @Test void expiredQueuedInputIsDiscardedInsteadOfBecomingPermanentHistory() {
        CommandResult queued = exports.create("order-register", Map.of(
                "from", "2027-01-25", "to", "2027-01-25"),
                UUID.randomUUID().toString());
        jdbc.update("UPDATE report_job_dataset SET created_at=CURRENT_TIMESTAMP "
                + "- INTERVAL '25 hours',discard_after=CURRENT_TIMESTAMP "
                + "- INTERVAL '1 hour' WHERE job_id=?", queued.resourceId());
        assertEquals(1, expiry.discardExpired());
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM report_job_dataset "
                + "WHERE job_id=?", Long.class, queued.resourceId()));
        assertEquals("FAILED", jdbc.queryForObject("SELECT state FROM report_job "
                + "WHERE id=?", String.class, queued.resourceId()));
    }

    @Test void reportClaimReclaimsInterruptedWorkFromTheSameCapturedDataset() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO report_job(id,requester_id,report_type,filters_json,as_of,"
                + "created_at,updated_at) VALUES (?,?, 'ORDER_REGISTER','{}'::jsonb,"
                + "CURRENT_TIMESTAMP-INTERVAL '1 hour',CURRENT_TIMESTAMP-INTERVAL '1 hour',"
                + "CURRENT_TIMESTAMP)", id, manager);
        jdbc.update("INSERT INTO report_job_dataset(job_id,manifest_json,row_count,byte_count,"
                + "part_count,created_at,discard_after) VALUES (?,'{}'::jsonb,0,0,0,"
                + "CURRENT_TIMESTAMP-INTERVAL '1 hour',CURRENT_TIMESTAMP+INTERVAL '23 hours')", id);
        ReportJobRepository.Claim first = reportJobs.claimNext("report-test-a");
        assertNotNull(first);
        assertEquals(id, first.id());
        jdbc.update("UPDATE report_job SET claimed_at=created_at,"
                + "lease_expires_at=created_at+INTERVAL '1 microsecond' WHERE id=?", id);
        ReportJobRepository.Claim second = reportJobs.claimNext("report-test-b");
        assertNotNull(second);
        assertEquals(id, second.id());
        assertEquals(2, second.attempts());
        assertFalse(reportJobs.progress(first, 40));
        assertFalse(reportJobs.complete(first, UUID.randomUUID(), new ReportPdfWriter.Result(
                java.nio.file.Path.of("unused.pdf"), "application/pdf", 1, 0, 10,
                "0".repeat(64))));
        assertTrue(reportJobs.progress(second, 40));
        assertTrue(reportJobs.isReferenced(second.token()));
        assertTrue(reportJobs.complete(second, second.token(), new ReportPdfWriter.Result(
                java.nio.file.Path.of("unused.pdf"), "application/pdf", 1, 0, 10,
                "0".repeat(64))));
        assertEquals("READY", reportJobs.view(id, manager).state());
        assertTrue(reportJobs.isReferenced(second.token()));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM report_job_dataset "
                + "WHERE job_id=?", Long.class, id));
    }

    @Test void expiredReadyReportClearsOnlyItsOwnArtifactReference() {
        UUID id = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        jdbc.update("INSERT INTO report_job(id,requester_id,report_type,filters_json,as_of,"
                + "state,attempts,progress_pct,next_attempt_at,result_storage_key,result_sha256,"
                + "result_byte_size,result_part_count,result_media_type,completed_at,expires_at,"
                + "created_at,updated_at) VALUES (?,?, 'ORDER_REGISTER','{}'::jsonb,"
                + "CURRENT_TIMESTAMP-INTERVAL '26 hours','READY',1,100,NULL,?, ?,10,1,"
                + "'application/pdf',CURRENT_TIMESTAMP-INTERVAL '25 hours',"
                + "CURRENT_TIMESTAMP-INTERVAL '1 hour',CURRENT_TIMESTAMP-INTERVAL '26 hours',"
                + "CURRENT_TIMESTAMP)", id, manager, key, "0".repeat(64));
        assertTrue(reportJobs.expireReady(100).stream().anyMatch(row -> key.equals(row.storageKey())));
        ReportJobRepository.View view = reportJobs.view(id, manager);
        assertEquals("EXPIRED", view.state());
        assertNull(view.storageKey());
        assertFalse(reportJobs.isReferenced(key));
    }

    @Test void queuedJobWithoutItsCapturedDatasetFailsWithoutLiveRequery() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO report_job(id,requester_id,report_type,filters_json,as_of,"
                + "created_at,updated_at) VALUES (?,?, 'ORDER_REGISTER','{}'::jsonb,"
                + "CURRENT_TIMESTAMP-INTERVAL '2 hours',CURRENT_TIMESTAMP-INTERVAL '2 hours',"
                + "CURRENT_TIMESTAMP)", id, manager);
        assertNull(reportJobs.claimNext("report-test-missing"));
        ReportJobRepository.View view = reportJobs.view(id, manager);
        assertEquals("FAILED", view.state());
        assertEquals("REPORT_DATASET_EXPIRED", view.errorCode());
    }

    @Test void failedRenderRetriesItsSavedInputAndKeepsProgressHonest() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO report_job(id,requester_id,report_type,filters_json,as_of,"
                + "created_at,updated_at) VALUES (?,?, 'ORDER_REGISTER','{}'::jsonb,"
                + "CURRENT_TIMESTAMP-INTERVAL '1 hour',CURRENT_TIMESTAMP-INTERVAL '1 hour',"
                + "CURRENT_TIMESTAMP)", id, manager);
        jdbc.update("INSERT INTO report_job_dataset(job_id,manifest_json,row_count,byte_count,"
                + "part_count,created_at,discard_after) VALUES (?,'{}'::jsonb,0,0,0,"
                + "CURRENT_TIMESTAMP-INTERVAL '1 hour',CURRENT_TIMESTAMP+INTERVAL '23 hours')", id);
        ReportJobRepository.Claim first = reportJobs.claimNext("report-retry-a");
        assertEquals(id, first.id());
        assertTrue(reportJobs.progress(first, 65));
        assertTrue(reportJobs.fail(first, "REPORT_RENDER_FAILED"));
        assertEquals("RETRY", reportJobs.view(id, manager).state());
        assertEquals(0, reportJobs.view(id, manager).progressPct());
        jdbc.update("UPDATE report_job SET next_attempt_at=clock_timestamp()-INTERVAL '1 second' "
                + "WHERE id=?", id);
        ReportJobRepository.Claim second = reportJobs.claimNext("report-retry-b");
        assertEquals(id, second.id());
        assertEquals(2, second.attempts());
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM report_job_dataset "
                + "WHERE job_id=?", Long.class, id));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> jsonMap(String text) {
        return json.readValue(text, Map.class);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> firstSavedRow(UUID job) {
        String rows = jdbc.queryForObject("SELECT rows_json::text FROM report_job_dataset_part "
                + "WHERE job_id=? AND part_number=0", String.class, job);
        return (Map<String, Object>) json.readValue(rows, List.class).getFirst();
    }

    private ReportResult pausedRead(Function<JdbcTemplate, ReportResult> reader,
            Runnable writer) throws Exception {
        CountDownLatch snapshotTaken = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        JdbcTemplate pausedClock = new JdbcTemplate(dataSource) {
            @Override public <T> T queryForObject(String sql, Class<T> requiredType) {
                T value = super.queryForObject(sql, requiredType);
                if (sql.equals("SELECT transaction_timestamp()")) {
                    snapshotTaken.countDown();
                    try { assertTrue(release.await(15, TimeUnit.SECONDS)); }
                    catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(exception);
                    }
                }
                return value;
            }
        };
        TransactionTemplate readTransaction = new TransactionTemplate(transactionManager);
        readTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        readTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        readTransaction.setReadOnly(true);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var result = executor.submit(() -> readTransaction.execute(ignored -> reader.apply(pausedClock)));
            assertTrue(snapshotTaken.await(15, TimeUnit.SECONDS), "Read did not take a snapshot");
            try { writer.run(); }
            finally { release.countDown(); }
            return result.get(15, TimeUnit.SECONDS);
        }
    }

    private void editQuantity(UUID order) {
        transactions.executeWithoutResult(ignored -> {
            jdbc.update("UPDATE order_line SET quantity=2.000,gross_before_discount=230.00,"
                    + "net_amount=200.00,vat_amount=30.00,gross_after_discount=230.00 "
                    + "WHERE order_id=?", order);
            jdbc.update("UPDATE sales_order SET total_before_discount=230.00,net_amount=200.00,"
                    + "vat_amount=30.00,gross_total=230.00,version=version+1 WHERE id=?", order);
        });
    }

    private ReportResult read(String key, Map<String, String> filters) {
        MultiValueMap<String, String> raw = new LinkedMultiValueMap<>();
        filters.forEach(raw::add);
        return controller.get(key, raw).getBody();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> groups(ReportResult result, String key) {
        return (List<Map<String, Object>>) result.totals().get(key);
    }

    private UUID user(String role, String name) {
        UUID id = UUID.randomUUID();
        String username = "matrix" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,?, 'test',false)",
                id, username, username, name);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code=?", UUID.randomUUID(), id, role);
        return id;
    }

    private UUID item(String name, String unit) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,?,?,'PRODUCT',?,115.00,true)", id, name, PRINTING, unit);
        return id;
    }

    private UUID order(UUID createdBy, String createdAt, int discountPct, UUID... items) {
        UUID id = UUID.randomUUID();
        int before = 115 * items.length;
        int discount = discountPct == 10 ? items.length * 11 : 0;
        transactions.executeWithoutResult(ignored -> {
            jdbc.update("INSERT INTO sales_order(id,number_value,created_by,pricing_mode,"
                    + "discount_pct,total_before_discount,discount_amount,net_amount,vat_amount,"
                    + "gross_total,created_at,updated_at) VALUES (?,nextval('order_number_seq'),?,"
                    + "'CATALOG',?,?,?,?,?, ?,CAST(? AS timestamptz),CAST(? AS timestamptz))",
                    id, createdBy, discountPct, before, discount,
                    discountPct == 10 ? 90 * items.length : 100 * items.length,
                    discountPct == 10 ? 13.5 * items.length : 15 * items.length,
                    discountPct == 10 ? 103.5 * items.length : before, createdAt, createdAt);
            for (int n = 0; n < items.length; n++) {
                String unit = items[n].equals(itemA) ? "قطعة" : "متر";
                jdbc.update("INSERT INTO order_line(id,order_id,position,catalog_item_id,"
                        + "category_id,category_code_snapshot,category_name_snapshot,kind_snapshot,"
                        + "name_snapshot,unit_snapshot,catalog_price_gross_snapshot,"
                        + "applied_unit_price_gross,quantity,vat_rate_pct,gross_before_discount,"
                        + "discount_amount,net_amount,vat_amount,gross_after_discount,"
                        + "catalog_version_snapshot) VALUES (?,?,?,?,?,'PRINTING','الطباعة',"
                        + "'PRODUCT',?,?,115.00,115.00,1.000,15,115.00,?,?,?,?,0)",
                        UUID.randomUUID(), id, n + 1, items[n], PRINTING,
                        items[n].equals(itemA) ? "صنف ألف" : "صنف باء", unit,
                        discountPct == 10 ? 11.50 : 0.00,
                        discountPct == 10 ? 90.00 : 100.00,
                        discountPct == 10 ? 13.50 : 15.00,
                        discountPct == 10 ? 103.50 : 115.00);
            }
        });
        return id;
    }

    private void editDiscount(UUID order) {
        transactions.executeWithoutResult(ignored -> {
            jdbc.update("UPDATE order_line SET discount_amount=11.50,net_amount=90.00,"
                    + "vat_amount=13.50,gross_after_discount=103.50 WHERE order_id=?", order);
            jdbc.update("UPDATE sales_order SET discount_pct=10,discount_amount=23.00,"
                    + "net_amount=180.00,vat_amount=27.00,gross_total=207.00,version=version+1 "
                    + "WHERE id=?", order);
        });
    }

    private void issue(UUID order, String time) {
        transactions.executeWithoutResult(ignored -> {
            UUID invoice = UUID.randomUUID();
            jdbc.update("INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,"
                    + "snapshot_json,snapshot_html,template_version) VALUES (?,? ,"
                    + "nextval('invoice_number_seq'),?,CAST(? AS timestamptz),"
                    + "CAST('{}' AS jsonb),'لقطة فاتورة','test-v1')", invoice, order, cashier, time);
            jdbc.update("UPDATE sales_order SET invoice_id=?,version=version+1 WHERE id=?",
                    invoice, order);
        });
    }

    private UUID pay(UUID order, String time) {
        UUID payment = UUID.randomUUID();
        transactions.executeWithoutResult(ignored -> {
            jdbc.update("INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,"
                    + "net_amount,vat_amount,gross_amount) SELECT ?,id,?,CAST(? AS timestamptz),"
                    + "net_amount,vat_amount,gross_total FROM sales_order WHERE id=?",
                    payment, cashier, time, order);
            jdbc.update("INSERT INTO receipt(id,payment_id,order_id,invoice_id,number_value,"
                    + "issued_by,issued_at,snapshot_json,snapshot_html,template_version) "
                    + "SELECT ?,?,id,invoice_id,nextval('receipt_number_seq'),?,"
                    + "CAST(? AS timestamptz),CAST('{}' AS jsonb),'لقطة إيصال','test-v1' "
                    + "FROM sales_order WHERE id=?", UUID.randomUUID(), payment, cashier,
                    time, order);
            jdbc.update("UPDATE sales_order SET status='PAID',version=version+1 WHERE id=?", order);
        });
        return payment;
    }

    private void refund(UUID order, UUID payment, String time) {
        transactions.executeWithoutResult(ignored -> {
            jdbc.update("INSERT INTO order_refund(id,order_id,payment_id,confirmed_by,"
                    + "refunded_at,net_amount,vat_amount,gross_amount) SELECT ?,order_id,id,?,"
                    + "CAST(? AS timestamptz),net_amount,vat_amount,gross_amount "
                    + "FROM order_payment WHERE id=?", UUID.randomUUID(), manager, time, payment);
            jdbc.update("UPDATE sales_order SET status='REFUNDED',version=version+1 WHERE id=?",
                    order);
        });
    }

    private void task(UUID createdBy, UUID tech, String status, String created,
            String started, String ended, String... options) {
        taskAt("2026-09-15T", createdBy, tech, status, created, started, ended, options);
    }

    private UUID taskAt(String day, UUID createdBy, UUID tech, String status,
            String created, String started, String ended, String... options) {
        UUID id = UUID.randomUUID();
        UUID file = UUID.randomUUID();
        transactions.executeWithoutResult(ignored -> {
            jdbc.update("INSERT INTO production_task(id,number_value,created_by,title,"
                    + "created_at,updated_at) VALUES (?,nextval('task_number_seq'),?,"
                    + "'مهمة مصفوفة',CAST(? AS timestamptz),CAST(? AS timestamptz))",
                    id, createdBy, day + created + "Z", day + created + "Z");
            jdbc.update("INSERT INTO file_object(id,storage_key,original_name,byte_size,"
                    + "mime_classification,sha256,uploader_id,verified_at) VALUES "
                    + "(?,?,'design.pdf',100,'application/pdf',?,?,CURRENT_TIMESTAMP)",
                    file, UUID.randomUUID(), "c".repeat(64), createdBy);
            jdbc.update("INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position) "
                    + "VALUES (?,?,?,'DESIGN',1)", id, file, createdBy);
            for (String option : options) jdbc.update("INSERT INTO task_application_option"
                    + "(task_id,option_code,label_snapshot) SELECT ?,code,name_ar "
                    + "FROM application_option WHERE code=?", id, option);
            if (started != null) jdbc.update("UPDATE production_task SET status='IN_PROGRESS',"
                    + "assigned_technician_id=?,started_at=CAST(? AS timestamptz),"
                    + "updated_at=CAST(? AS timestamptz) WHERE id=?", tech,
                    day + started + "Z", day + started + "Z", id);
            if (ended != null) jdbc.update("UPDATE production_task SET status=?,"
                    + "ended_at=CAST(? AS timestamptz),failure_reason=?,"
                    + "updated_at=CAST(? AS timestamptz) WHERE id=?", status,
                    day + ended + "Z", status.equals("FAILED") ? "تعذر التنفيذ" : null,
                    day + ended + "Z", id);
        });
        return id;
    }

    private void actor(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }
}

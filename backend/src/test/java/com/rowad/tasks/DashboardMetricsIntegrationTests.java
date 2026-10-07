package com.rowad.tasks;

import com.rowad.dashboard.DashboardService;
import com.rowad.operations.BusinessRuleException;
import com.rowad.orders.OrderLineConfiguration;
import com.rowad.orders.OrderService;
import com.rowad.payments.PaymentService;
import com.rowad.shared.api.OrderCreateRequestDto;
import com.rowad.shared.api.OrderItemRequestDto;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.tasks.files.TaskAttachmentService.Selection;
import com.rowad.tasks.files.TemporaryUploadService;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class DashboardMetricsIntegrationTests {
    private static final UUID PRINTING = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static TaskAcceptanceScope scope;

    @DynamicPropertySource static void disposable(DynamicPropertyRegistry registry) throws Exception {
        scope = TaskAcceptanceScope.open("rowad_dashboard_");
        scope.bind(registry);
    }
    @AfterAll static void cleanup() throws Exception { if (scope != null) scope.close(); }
    @AfterEach void clearActor() {
        if (manager != null) jdbc.update("DELETE FROM user_role WHERE user_id=? AND role_id="
                + "'00000000-0000-4000-8100-000000000003'", manager);
        jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) "
                + "SELECT ?,r.id,'orders.read.own' FROM app_role r WHERE r.code='EMPLOYEE' "
                + "AND NOT EXISTS (SELECT 1 FROM role_permission p WHERE p.role_id=r.id "
                + "AND p.permission_key='orders.read.own')", UUID.randomUUID());
        TaskAcceptanceScope.clearActor();
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private DashboardService dashboard;
    @Autowired private OrderService orders;
    @Autowired private PaymentService payments;
    @Autowired private TaskDraftService tasks;
    @Autowired private TemporaryUploadService uploads;
    private UUID employee;
    private UUID other;
    private UUID designer;
    private UUID technician;
    private UUID manager;
    private UUID cashier;
    private UUID item;

    @BeforeEach void seed() {
        jdbc.update("INSERT INTO app_role(id,code,name_ar,description_ar,protected) "
                + "VALUES (?,'DESIGNER','مصمم','مصمم',false) ON CONFLICT (code) DO NOTHING", UUID.randomUUID());
        jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) "
                + "SELECT ?,id,'orders.create' FROM app_role WHERE code='DESIGNER' "
                + "AND NOT EXISTS (SELECT 1 FROM role_permission p WHERE p.role_id=app_role.id "
                + "AND p.permission_key='orders.create')", UUID.randomUUID());
        jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) "
                + "SELECT ?,id,'orders.read.own' FROM app_role WHERE code='DESIGNER' "
                + "AND NOT EXISTS (SELECT 1 FROM role_permission p WHERE p.role_id=app_role.id "
                + "AND p.permission_key='orders.read.own')", UUID.randomUUID());
        employee = scope.user(jdbc, "EMPLOYEE", "موظف لوحة البيانات");
        other = scope.user(jdbc, "EMPLOYEE", "موظف آخر");
        designer = scope.user(jdbc, "DESIGNER", "مصمم لوحة البيانات");
        technician = scope.user(jdbc, "TECHNICIAN", "فني لوحة البيانات");
        manager = scope.user(jdbc, "SYSTEM_MANAGER", "مدير لوحة البيانات");
        cashier = scope.user(jdbc, "CASHIER", "أمين لوحة البيانات");
        item = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'منتج لوحة البيانات',?,'PRODUCT','قطعة',115.00,true)", item, PRINTING);
    }

    @Test void metricsUseCurrentGrantsOwnScopeAndCreatedAndPaidMonth() {
        UUID ownPaid = order(employee);
        UUID oldCreatedPaidNow = order(employee);
        jdbc.update("UPDATE sales_order SET created_at=? WHERE id=?",
                Timestamp.from(java.time.LocalDate.now(ZoneId.of("Asia/Riyadh"))
                        .withDayOfMonth(1).minusDays(1).atStartOfDay(ZoneId.of("Asia/Riyadh"))
                        .toInstant()), oldCreatedPaidNow);
        UUID otherOrder = order(other);
        order(designer);
        TaskAcceptanceScope.actor(cashier, 0);
        payments.confirm(ownPaid, TaskAcceptanceScope.key());
        payments.confirm(oldCreatedPaidNow, TaskAcceptanceScope.key());
        payments.confirm(otherOrder, TaskAcceptanceScope.key());
        task(employee, ownPaid);
        task(other, otherOrder);

        TaskAcceptanceScope.actor(employee, 0);
        var own = dashboard.read();
        assertEquals(15, own.availableMetrics().size());
        assertEquals(6, own.selectedKeys().size());
        assertEquals("2", values(own).get("ORDERS_TOTAL"));
        assertEquals("0", values(own).get("ORDERS_PENDING"));
        assertEquals("2", values(own).get("ORDERS_PAID"));
        assertEquals("1", values(own).get("ORDERS_THIS_MONTH"));
        assertEquals("1", values(own).get("SALES_THIS_MONTH_COUNT"));
        assertEquals("115.00", values(own).get("SALES_THIS_MONTH_AMOUNT"));
        assertEquals("1", values(own).get("TASKS_TOTAL"));
        assertTrue(own.availableMetrics().stream().allMatch(m -> m.scope().equals("OWN")));

        TaskAcceptanceScope.actor(designer, 0);
        assertEquals("1", values(dashboard.read()).get("ORDERS_TOTAL"));
        assertEquals("0", values(dashboard.read()).get("SALES_THIS_MONTH_COUNT"));

        TaskAcceptanceScope.actor(technician, 0);
        var technicianView = dashboard.read();
        assertEquals(8, technicianView.availableMetrics().size());
        assertFalse(values(technicianView).containsKey("ORDERS_TOTAL"));
        assertEquals("2", values(technicianView).get("TASKS_TOTAL"));

        TaskAcceptanceScope.actor(manager, 0);
        var all = dashboard.read();
        assertEquals("4", values(all).get("ORDERS_TOTAL"));
        assertEquals("1", values(all).get("ORDERS_PENDING"));
        assertEquals("2", values(all).get("SALES_THIS_MONTH_COUNT"));
        assertEquals("2", values(all).get("TASKS_TOTAL"));
        assertTrue(all.availableMetrics().stream().allMatch(m -> m.scope().equals("ALL")));
    }

    @Test void selectionPersistsRejectsStaleAndUnavailableAndFiltersAfterGrantRemoval() {
        TaskAcceptanceScope.actor(employee, 0);
        var first = dashboard.read();
        List<String> choice = new ArrayList<>(first.selectedKeys());
        java.util.Collections.reverse(choice);
        var saved = dashboard.update(0, new DashboardService.Selection(choice));
        assertEquals(1, saved.preferencesVersion());
        assertEquals(choice, saved.selectedKeys());
        assertEquals(choice, dashboard.read().selectedKeys());
        assertEquals("DASHBOARD_PREFERENCES_STALE", assertThrows(BusinessRuleException.class,
                () -> dashboard.update(0, new DashboardService.Selection(choice))).code());
        assertEquals("DASHBOARD_SELECTION_INVALID", assertThrows(BusinessRuleException.class,
                () -> dashboard.update(1, new DashboardService.Selection(List.of(
                        "ORDERS_TOTAL", "ORDERS_TOTAL", "TASKS_TOTAL", "TASKS_COMPLETED",
                        "ORDERS_PAID", "ORDERS_PENDING")))).code());
        jdbc.update("DELETE FROM role_permission WHERE role_id=(SELECT id FROM app_role "
                + "WHERE code='EMPLOYEE') AND permission_key IN ('orders.read.own','orders.read.all')");
        var narrowed = dashboard.read();
        assertEquals(8, narrowed.availableMetrics().size());
        assertEquals(6, narrowed.selectedKeys().size());
        assertTrue(narrowed.selectedKeys().stream().allMatch(key -> key.startsWith("TASKS_")));
        assertEquals("DASHBOARD_SELECTION_INVALID", assertThrows(BusinessRuleException.class,
                () -> dashboard.update(1, new DashboardService.Selection(choice))).code());
    }

    private UUID order(UUID creator) {
        TaskAcceptanceScope.actor(creator, 0);
        return orders.create(new OrderCreateRequestDto("عميل المؤشرات", "0512345678", null, null,
                "CATALOG", 0, List.of(new OrderItemRequestDto(item, 0L,
                new QuantityAmount(new BigDecimal("1.000")), null, null,
                new OrderLineConfiguration(1, null, null, List.of(), 0, null)))),
                TaskAcceptanceScope.key()).resourceId();
    }

    private void task(UUID creator, UUID orderId) {
        TaskAcceptanceScope.actor(creator, 0);
        UUID upload = scope.upload(uploads, creator, "dashboard-design.pdf");
        UUID lineId = jdbc.queryForObject("SELECT id FROM order_line WHERE order_id=?",
                UUID.class, orderId);
        tasks.create(new TaskDraftService.Draft("مهمة لوحة البيانات", null, null, List.of(),
                List.of(new Selection(upload, null, AttachmentKind.DESIGN, 1, lineId)),
                orderId, List.of(lineId)), TaskAcceptanceScope.key());
    }

    private static Map<String, String> values(DashboardService.View view) {
        return view.availableMetrics().stream().collect(Collectors.toMap(
                DashboardService.MetricValue::key, DashboardService.MetricValue::value));
    }
}

package com.rowad.identity;

import com.rowad.operations.BusinessRuleException;
import com.rowad.orders.OrderPolicy;
import com.rowad.orders.OrderStatus;
import com.rowad.shared.validation.OrderListQuery;
import com.rowad.shared.validation.PageQuery;
import com.rowad.tasks.TaskPolicy;
import com.rowad.tasks.TaskStatus;
import com.rowad.testing.DisposableDatabaseGuard;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

/** The KB 5.1/5.2 seed matrix and protected/ownership boundaries on real PostgreSQL. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class AuthorizationITTests {
    private static final UUID PRINTING = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final Set<String> EMPLOYEE = Set.of(
            "orders.create", "orders.read.own", "orders.update.own", "orders.delete.own",
            "invoices.issue.own", "documents.print.own", "tasks.create", "tasks.read.own",
            "tasks.update.own", "tasks.delete.own");
    private static final Set<String> CASHIER = Set.of(
            "orders.create", "orders.read.all", "orders.update.own", "orders.delete.own",
            "invoices.issue.all", "documents.print.all", "payments.confirm", "tasks.create",
            "tasks.read.all", "tasks.update.own", "tasks.delete.own");
    private static final Set<String> MANAGER = Set.of(
            "orders.read.all", "documents.print.all", "refunds.confirm", "tasks.read.all",
            "reports.read", "reports.export", "users.manage", "roles.manage",
            "catalog.manage", "settings.manage", "operations.read", "orders.review",
            "complaints.read", "audit.read");
    private static final Set<String> TECHNICIAN = Set.of(
            "tasks.read.all", "tasks.start", "tasks.complete.assigned", "tasks.fail.assigned");

    @DynamicPropertySource
    static void disposableOnly(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private AuthorizationPolicy authorization;
    @Autowired private ScopedReadService reads;
    @Autowired private PolicyCommandGuard commands;
    @Autowired private OrderPolicy orderPolicy;
    @Autowired private TaskPolicy taskPolicy;

    private UUID employee;
    private UUID cashier;
    private UUID manager;
    private UUID technician;
    private UUID managerEmployee;
    private UUID managerCashier;
    private UUID employeeOrder;
    private UUID managerEmployeeOrder;
    private UUID managerCashierOrder;
    private UUID employeeTask;
    private UUID managerEmployeeTask;
    private UUID managerCashierTask;
    private UUID employeeFile;

    @BeforeEach
    void seed() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        employee = user("EMPLOYEE");
        cashier = user("CASHIER");
        manager = user("SYSTEM_MANAGER");
        technician = user("TECHNICIAN");
        managerEmployee = user("EMPLOYEE");
        managerCashier = user("CASHIER");
        UUID item = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'منتج حدود الصلاحيات',?,'PRODUCT','قطعة',115.00,true)", item, PRINTING);
        employeeOrder = order(employee, item);
        managerEmployeeOrder = order(managerEmployee, item);
        managerCashierOrder = order(managerCashier, item);
        employeeTask = task(employee);
        managerEmployeeTask = task(managerEmployee);
        managerCashierTask = task(managerCashier);
        employeeFile = UUID.randomUUID();
        jdbc.update("INSERT INTO file_object(id,storage_key,original_name,byte_size,"
                + "mime_classification,sha256,uploader_id,verified_at) "
                + "VALUES (?,?, 'design.pdf',1,'application/pdf',?,?,CURRENT_TIMESTAMP)",
                employeeFile, UUID.randomUUID(), "a".repeat(64), employee);
        jdbc.update("INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position) "
                + "VALUES (?,?,?,'DESIGN',1)", employeeTask, employeeFile, employee);
    }

    @AfterEach
    void clearSession() { SecurityContextHolder.clearContext(); }

    private UUID user(String... roles) {
        UUID id = UUID.randomUUID();
        String name = "authit" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'اختبار الصلاحيات',"
                + "'test-only-not-for-login',false)", id, name, name);
        for (String role : roles) {
            jdbc.update("INSERT INTO user_role(id,user_id,role_id) "
                    + "SELECT ?,?,id FROM app_role WHERE code=?", UUID.randomUUID(), id, role);
        }
        return id;
    }

    private UUID order(UUID creator, UUID item) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO sales_order(id,number_value,created_by,pricing_mode,"
                + "discount_pct,total_before_discount,discount_amount,net_amount,vat_amount,gross_total) "
                + "VALUES (?,nextval('order_number_seq'),?,'CATALOG',0,115,0,100,15,115)",
                id, creator);
        jdbc.update("INSERT INTO order_line(id,order_id,position,catalog_item_id,category_id,"
                + "category_code_snapshot,category_name_snapshot,kind_snapshot,name_snapshot,"
                + "unit_snapshot,catalog_price_gross_snapshot,applied_unit_price_gross,quantity,"
                + "vat_rate_pct,gross_before_discount,discount_amount,net_amount,vat_amount,"
                + "gross_after_discount) VALUES (?,?,1,?,?,'PRINTING','الطباعة','PRODUCT',"
                + "'منتج حدود الصلاحيات','قطعة',115,115,1,15,115,0,100,15,115)",
                UUID.randomUUID(), id, item, PRINTING);
        return id;
    }

    private UUID task(UUID creator) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO production_task(id,number_value,created_by,title) "
                + "VALUES (?,nextval('task_number_seq'),?,'مهمة حدود الصلاحيات')", id, creator);
        return id;
    }

    private AuthorizationPolicy.Actor as(UUID user) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(user, 0), null, List.of()));
        return authorization.currentActor();
    }

    @Test
    void allSeededGrantsAndSoleProtectedManagerMatchTheKbExactly() {
        Set<String> seededKeys = Set.copyOf(jdbc.query("SELECT permission_key FROM permission",
                (row, index) -> row.getString(1)));
        assertEquals(29, seededKeys.size());
        assertEquals(ImplementedPermissions.KEYS, seededKeys);
        assertGrants(employee, EMPLOYEE, false);
        assertGrants(cashier, CASHIER, false);
        assertGrants(manager, MANAGER, true);
        assertGrants(technician, TECHNICIAN, false);
        assertGrants(managerEmployee, EMPLOYEE, false);
        assertGrants(managerCashier, CASHIER, false);
        assertFalse(as(manager).has("orders.update.own"));
        assertFalse(as(manager).has("tasks.update.own"));
        assertFalse(as(managerEmployee).has("payments.confirm"));
        assertTrue(as(managerCashier).has("payments.confirm"));
        assertFalse(as(technician).has("orders.read.all"));
    }

    private void assertGrants(UUID user, Set<String> expected, boolean protectedManager) {
        AuthorizationPolicy.Actor actor = as(user);
        assertEquals(expected, actor.grants());
        assertEquals(protectedManager, actor.protectedManager());
        for (String key : ImplementedPermissions.KEYS) {
            assertEquals(expected.contains(key), actor.has(key), key + " for " + user);
        }
    }

    @Test
    void protectedAdministrationAndRefundsCannotBeClonedIntoTechnicianRole() {
        for (UUID ordinary : List.of(employee, cashier, technician)) {
            AuthorizationPolicy.Actor actor = as(ordinary);
            assertThrows(AccessDeniedException.class,
                    () -> authorization.requireProtectedManagerGrant(actor, "users.manage"));
            assertThrows(AccessDeniedException.class,
                    () -> authorization.requireProtectedManagerGrant(actor, "roles.manage"));
            assertThrows(AccessDeniedException.class,
                    () -> authorization.requireRefundConfirmation(actor));
        }
        UUID custom = UUID.randomUUID();
        jdbc.update("INSERT INTO app_role(id,code,name_ar,description_ar,protected) "
                + "VALUES (?,?,'نسخ اختبار','نسخ اختبار',false)", custom,
                "COPIED_" + custom.toString().replace("-", "").toUpperCase());
        for (String key : List.of("users.manage", "roles.manage", "refunds.confirm")) {
            jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) VALUES (?,?,?)",
                    UUID.randomUUID(), custom, key);
        }
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",
                UUID.randomUUID(), technician, custom);
        AuthorizationPolicy.Actor copied = as(technician);
        assertTrue(copied.has("users.manage"));
        assertTrue(copied.has("refunds.confirm"));
        assertFalse(copied.protectedManager());
        assertThrows(AccessDeniedException.class,
                () -> authorization.requireProtectedManagerGrant(copied, "users.manage"));
        assertThrows(AccessDeniedException.class,
                () -> authorization.requireRefundConfirmation(copied));
        AuthorizationPolicy.Actor administrator = as(manager);
        assertDoesNotThrow(() -> authorization.requireProtectedManagerGrant(administrator, "users.manage"));
        assertDoesNotThrow(() -> authorization.requireProtectedManagerGrant(administrator, "roles.manage"));
        assertDoesNotThrow(() -> authorization.requireRefundConfirmation(administrator));
        for (UUID ordinary : List.of(managerEmployee, managerCashier)) {
            AuthorizationPolicy.Actor actor = as(ordinary);
            assertThrows(AccessDeniedException.class,
                    () -> authorization.requireProtectedManagerGrant(actor, "users.manage"));
        }
    }

    @Test
    void operationsReadNeedsBothProtectedManagerMembershipAndExplicitGrant() {
        for (UUID ordinary : List.of(employee, cashier, technician)) {
            AuthorizationPolicy.Actor actor = as(ordinary);
            assertThrows(AccessDeniedException.class,
                    () -> authorization.requireProtectedManagerGrant(actor, "operations.read"));
        }
        UUID custom = UUID.randomUUID();
        jdbc.update("INSERT INTO app_role(id,code,name_ar,description_ar,protected) "
                + "VALUES (?,?,'حالة نسخ اختبار','حالة نسخ اختبار',false)", custom,
                "OPS_" + custom.toString().replace("-", "").toUpperCase());
        jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) VALUES (?,?,?)",
                UUID.randomUUID(), custom, "operations.read");
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",
                UUID.randomUUID(), technician, custom);
        AuthorizationPolicy.Actor copied = as(technician);
        assertTrue(copied.has("operations.read"));
        assertFalse(copied.protectedManager());
        assertThrows(AccessDeniedException.class,
                () -> authorization.requireProtectedManagerGrant(copied, "operations.read"));
        assertDoesNotThrow(() -> authorization.requireProtectedManagerGrant(
                as(manager), "operations.read"));
        jdbc.update("DELETE FROM role_permission WHERE role_id=(SELECT id FROM app_role "
                + "WHERE code='SYSTEM_MANAGER') AND permission_key='operations.read'");
        AuthorizationPolicy.Actor noGrant = as(manager);
        assertTrue(noGrant.protectedManager());
        assertThrows(AccessDeniedException.class,
                () -> authorization.requireProtectedManagerGrant(noGrant, "operations.read"));
    }

    @Test
    void ownAllAndGuessedObjectReadsNeverLeakFinancialOrTaskRows() {
        as(employee);
        assertEquals(1, reads.orders(OrderListQuery.parse(Map.of())).totalElements());
        assertEquals(1, reads.tasks(PageQuery.parse(Map.of())).totalElements());
        assertEquals(employeeOrder, reads.order(employeeOrder).id());
        assertEquals(employeeTask, reads.task(employeeTask).id());
        assertEquals(employeeFile, reads.taskFile(employeeTask, employeeFile).fileId());
        assertEquals("NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> reads.order(managerEmployeeOrder)).code());
        assertEquals("NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> reads.task(managerEmployeeTask)).code());
        assertEquals("NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> reads.taskFile(managerEmployeeTask, employeeFile)).code());
        assertEquals("NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> reads.order(UUID.randomUUID())).code());

        as(cashier);
        assertEquals(3, reads.orders(OrderListQuery.parse(Map.of())).totalElements());
        assertEquals(3, reads.tasks(PageQuery.parse(Map.of())).totalElements());
        assertEquals(employeeOrder, reads.order(employeeOrder).id());
        as(manager);
        assertEquals(3, reads.orders(OrderListQuery.parse(Map.of())).totalElements());
        assertEquals(3, reads.tasks(PageQuery.parse(Map.of())).totalElements());
        as(managerEmployee);
        assertEquals("NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> reads.order(employeeOrder)).code());
        assertEquals(managerEmployeeOrder, reads.order(managerEmployeeOrder).id());
        as(managerCashier);
        assertEquals(employeeOrder, reads.order(employeeOrder).id());
        as(technician);
        assertThrows(AccessDeniedException.class, () -> reads.order(employeeOrder));
        assertThrows(AccessDeniedException.class,
                () -> reads.orders(OrderListQuery.parse(Map.of())));
        assertEquals(3, reads.tasks(PageQuery.parse(Map.of())).totalElements());
        assertEquals(employeeTask, reads.task(employeeTask).id());
        assertEquals("NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> reads.task(UUID.randomUUID())).code());
    }

    @Test
    void ordinaryRolesStillObeyCreatorInvoiceStateVersionAndAssigneeGuards() {
        as(manager);
        assertThrows(AccessDeniedException.class,
                () -> commands.requireOrder(employeeOrder, OrderPolicy.Action.UPDATE, 0));
        assertThrows(AccessDeniedException.class,
                () -> commands.requireTask(employeeTask, TaskPolicy.Action.UPDATE, 0));
        as(managerEmployee);
        assertEquals(managerEmployeeOrder,
                commands.requireOrder(managerEmployeeOrder, OrderPolicy.Action.UPDATE, 0).id());
        assertEquals(managerEmployeeTask,
                commands.requireTask(managerEmployeeTask, TaskPolicy.Action.UPDATE, 0).id());
        assertThrows(AccessDeniedException.class,
                () -> commands.requireOrder(employeeOrder, OrderPolicy.Action.UPDATE, 0));
        assertThrows(AccessDeniedException.class,
                () -> commands.requireTask(employeeTask, TaskPolicy.Action.DELETE, 0));
        as(managerCashier);
        assertEquals(managerCashierOrder,
                commands.requireOrder(managerCashierOrder, OrderPolicy.Action.UPDATE, 0).id());
        assertEquals(managerCashierTask,
                commands.requireTask(managerCashierTask, TaskPolicy.Action.UPDATE, 0).id());
        assertThrows(AccessDeniedException.class,
                () -> commands.requireOrder(employeeOrder, OrderPolicy.Action.DELETE, 0));
        assertTrue(as(managerCashier).has("payments.confirm"));
        assertFalse(as(managerEmployee).has("payments.confirm"));

        AuthorizationPolicy.Actor combined = as(managerEmployee);
        OrderPolicy.Facts draft = new OrderPolicy.Facts(managerEmployeeOrder, managerEmployee,
                OrderStatus.PENDING_PAYMENT, null, 0);
        assertDoesNotThrow(() -> orderPolicy.require(combined, draft, OrderPolicy.Action.UPDATE, 0));
        assertThrows(BusinessRuleException.class, () -> orderPolicy.require(combined,
                new OrderPolicy.Facts(draft.id(), draft.createdBy(), draft.status(), UUID.randomUUID(), 0),
                OrderPolicy.Action.UPDATE, 0));
        assertThrows(BusinessRuleException.class, () -> orderPolicy.require(combined,
                new OrderPolicy.Facts(draft.id(), draft.createdBy(), OrderStatus.PAID, null, 0),
                OrderPolicy.Action.UPDATE, 0));
        assertThrows(BusinessRuleException.class,
                () -> orderPolicy.require(combined, draft, OrderPolicy.Action.UPDATE, 2));
        TaskPolicy.Facts started = new TaskPolicy.Facts(employeeTask, employee,
                TaskStatus.IN_PROGRESS, technician, 1);
        assertThrows(AccessDeniedException.class,
                () -> taskPolicy.require(combined, started, TaskPolicy.Action.COMPLETE, 1));
        assertThrows(BusinessRuleException.class, () -> taskPolicy.require(combined,
                new TaskPolicy.Facts(managerEmployeeTask, managerEmployee, TaskStatus.IN_PROGRESS,
                        technician, 1), TaskPolicy.Action.UPDATE, 1));
        AuthorizationPolicy.Actor tech = as(technician);
        assertDoesNotThrow(() -> taskPolicy.require(tech, started, TaskPolicy.Action.COMPLETE, 1));
        assertThrows(AccessDeniedException.class, () -> taskPolicy.require(tech,
                new TaskPolicy.Facts(started.id(), started.createdBy(), started.status(),
                        UUID.randomUUID(), started.version()), TaskPolicy.Action.FAIL, 1));
        assertThrows(AccessDeniedException.class,
                () -> authorization.requireReportRead(authorization.currentActor()));
        assertThrows(AccessDeniedException.class,
                () -> authorization.requireReportExport(authorization.currentActor()));
    }
}

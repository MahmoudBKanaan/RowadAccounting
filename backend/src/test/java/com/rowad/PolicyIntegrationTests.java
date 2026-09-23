package com.rowad;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.PolicyCommandGuard;
import com.rowad.identity.ScopedReadService;
import com.rowad.identity.SessionActor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.orders.OrderPolicy;
import com.rowad.shared.validation.OrderListQuery;
import com.rowad.shared.validation.PageQuery;
import com.rowad.tasks.TaskPolicy;
import com.rowad.testing.DisposableDatabaseGuard;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class PolicyIntegrationTests {
    private static final UUID PRINTING_CATEGORY = UUID.fromString("00000000-0000-4000-8000-000000000001");

    @DynamicPropertySource
    static void refuseNonDisposableDatabaseBeforeContextStarts(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private AuthorizationPolicy authorization;
    @Autowired private ScopedReadService reads;
    @Autowired private PolicyCommandGuard commands;

    private UUID creator;
    private UUID coworker;
    private UUID manager;
    private UUID technician;
    private UUID order;
    private UUID task;
    private UUID file;

    private UUID user(String role) {
        UUID id = UUID.randomUUID();
        String username = "test" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user (id, username, normalized_username, display_name, password_hash, "
                + "must_change_password) VALUES (?, ?, ?, 'مستخدم اختباري', 'test-only-hash', false)",
                id, username, username);
        jdbc.update("INSERT INTO user_role (id, user_id, role_id) "
                + "SELECT ?, ?, id FROM app_role WHERE code = ?", UUID.randomUUID(), id, role);
        return id;
    }

    private void session(UUID userId) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(userId, 0), null, List.of()));
    }

    @BeforeEach
    void data() {
        creator = user("EMPLOYEE");
        coworker = user("EMPLOYEE");
        manager = user("SYSTEM_MANAGER");
        technician = user("TECHNICIAN");
        UUID item = UUID.randomUUID();
        order = UUID.randomUUID();
        task = UUID.randomUUID();
        file = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item (id, name_ar, category_id, kind, unit, gross_price, active) "
                + "VALUES (?, 'منتج اختبار', ?, 'PRODUCT', 'قطعة', 115.00, true)", item, PRINTING_CATEGORY);
        jdbc.update("INSERT INTO sales_order (id, number_value, created_by, pricing_mode, "
                + "discount_pct, total_before_discount, discount_amount, net_amount, vat_amount, gross_total) "
                + "VALUES (?, nextval('order_number_seq'), ?, 'CATALOG', 0, 115.00, 0.00, 100.00, 15.00, 115.00)",
                order, creator);
        jdbc.update("INSERT INTO order_line (id, order_id, position, catalog_item_id, category_id, "
                + "category_code_snapshot, category_name_snapshot, kind_snapshot, name_snapshot, "
                + "unit_snapshot, catalog_price_gross_snapshot, applied_unit_price_gross, quantity, "
                + "vat_rate_pct, gross_before_discount, discount_amount, net_amount, vat_amount, "
                + "gross_after_discount) VALUES (?, ?, 1, ?, ?, 'PRINTING', 'الطباعة', 'PRODUCT', "
                + "'منتج اختبار', 'قطعة', 115.00, 115.00, 1.000, 15, 115.00, 0.00, 100.00, 15.00, 115.00)",
                UUID.randomUUID(), order, item, PRINTING_CATEGORY);
        jdbc.update("INSERT INTO production_task (id, number_value, created_by, title) "
                + "VALUES (?, nextval('task_number_seq'), ?, 'مهمة اختبار')", task, creator);
        jdbc.update("INSERT INTO file_object (id, storage_key, original_name, byte_size, "
                + "mime_classification, sha256, uploader_id, verified_at) "
                + "VALUES (?, ?, 'design.pdf', 100, 'application/pdf', ?, ?, CURRENT_TIMESTAMP)",
                file, UUID.randomUUID(), "a".repeat(64), creator);
        jdbc.update("INSERT INTO task_attachment (task_id, file_id, attached_by, kind, position) "
                + "VALUES (?, ?, ?, 'DESIGN', 1)", task, file, creator);
    }

    @AfterEach
    void clearSession() { SecurityContextHolder.clearContext(); }

    @Test
    void actorIsSessionBoundAndGrantChangesAndRevocationAreReadLive() {
        assertThrows(AuthenticationCredentialsNotFoundException.class, authorization::currentActor);
        session(creator);
        assertTrue(authorization.currentActor().has("orders.update.own"));
        assertFalse(authorization.currentActor().protectedManager());
        jdbc.update("DELETE FROM user_role WHERE user_id = ?", creator);
        assertFalse(authorization.currentActor().has("orders.update.own"));
        jdbc.update("UPDATE app_user SET auth_version = auth_version + 1 WHERE id = ?", creator);
        assertThrows(AuthenticationCredentialsNotFoundException.class, authorization::currentActor);
    }

    @Test
    void ownScopeFiltersListsDetailsAndFilesBeforeReturningRows() {
        session(coworker);
        assertEquals(0, reads.orders(OrderListQuery.parse(Map.of())).totalElements());
        assertEquals(0, reads.tasks(PageQuery.parse(Map.of())).totalElements());
        assertThrows(BusinessRuleException.class, () -> reads.order(order));
        assertThrows(BusinessRuleException.class, () -> reads.task(task));
        assertThrows(BusinessRuleException.class, () -> reads.taskFile(task, file));
        session(creator);
        assertEquals(1, reads.orders(OrderListQuery.parse(Map.of())).totalElements());
        assertEquals(1, reads.tasks(PageQuery.parse(Map.of())).totalElements());
        assertEquals(order, reads.order(order).id());
        assertEquals(file, reads.taskFile(task, file).fileId());
        session(technician);
        assertThrows(AccessDeniedException.class, () -> reads.order(order));
        assertEquals(task, reads.task(task).id());
        assertEquals(file, reads.taskFile(task, file).fileId());
    }

    @Test
    void documentScopeAndExplicitReportGrantsApply() {
        UUID invoice = UUID.randomUUID();
        jdbc.update("INSERT INTO invoice (id, order_id, number_value, issued_by, issued_at, "
                + "snapshot_json, snapshot_html, template_version) "
                + "VALUES (?, ?, nextval('invoice_number_seq'), ?, CURRENT_TIMESTAMP, "
                + "'{}'::jsonb, '<p>فاتورة اختبار</p>', 'v1')", invoice, order, creator);
        jdbc.update("UPDATE sales_order SET invoice_id = ?, version = version + 1 WHERE id = ?",
                invoice, order);
        session(coworker);
        assertThrows(BusinessRuleException.class, () -> reads.invoice(order, invoice));
        session(creator);
        assertEquals(invoice, reads.invoice(order, invoice).id());
        session(manager);
        assertEquals(invoice, reads.invoice(order, invoice).id());
        authorization.requireReportRead(authorization.currentActor());
        authorization.requireReportExport(authorization.currentActor());
        assertThrows(AccessDeniedException.class,
                () -> commands.requireOrder(order, OrderPolicy.Action.UPDATE, 1));
    }

    @Test
    void transactionGuardRechecksOwnerStateAndVersion() {
        session(creator);
        assertEquals(order, commands.requireOrder(order, OrderPolicy.Action.UPDATE, 0).id());
        assertEquals(task, commands.requireTask(task, TaskPolicy.Action.UPDATE, 0).id());
        assertThrows(BusinessRuleException.class,
                () -> commands.requireOrder(order, OrderPolicy.Action.UPDATE, 3));
        session(coworker);
        assertThrows(AccessDeniedException.class,
                () -> commands.requireOrder(order, OrderPolicy.Action.UPDATE, 0));
        assertThrows(AccessDeniedException.class,
                () -> commands.requireTask(task, TaskPolicy.Action.UPDATE, 0));
        session(manager);
        assertThrows(AccessDeniedException.class,
                () -> commands.requireTask(task, TaskPolicy.Action.UPDATE, 0));
        authorization.requireProtectedManagerGrant(authorization.currentActor(), "users.manage");
        jdbc.update("INSERT INTO user_role (id, user_id, role_id) "
                + "SELECT ?, ?, id FROM app_role WHERE code = 'EMPLOYEE'", UUID.randomUUID(), manager);
        assertTrue(authorization.currentActor().has("orders.update.own"));
        assertThrows(AccessDeniedException.class,
                () -> commands.requireOrder(order, OrderPolicy.Action.UPDATE, 0));
        jdbc.update("UPDATE production_task SET status = 'IN_PROGRESS', assigned_technician_id = ?, "
                + "started_at = CURRENT_TIMESTAMP, version = version + 1 WHERE id = ?", technician, task);
        assertThrows(AccessDeniedException.class,
                () -> commands.requireTask(task, TaskPolicy.Action.UPDATE, 1));
        session(creator);
        assertThrows(BusinessRuleException.class,
                () -> commands.requireTask(task, TaskPolicy.Action.UPDATE, 1));
        session(manager);
        jdbc.update("INSERT INTO user_role (id, user_id, role_id) "
                + "SELECT ?, ?, id FROM app_role WHERE code = 'TECHNICIAN'", UUID.randomUUID(), manager);
        assertThrows(AccessDeniedException.class,
                () -> commands.requireTask(task, TaskPolicy.Action.COMPLETE, 1));
        session(technician);
        assertEquals(task, commands.requireTask(task, TaskPolicy.Action.COMPLETE, 1).id());
        assertThrows(AccessDeniedException.class,
                () -> authorization.requireProtectedManagerGrant(authorization.currentActor(), "users.manage"));
    }
}

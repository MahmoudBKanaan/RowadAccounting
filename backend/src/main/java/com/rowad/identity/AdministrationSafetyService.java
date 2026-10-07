package com.rowad.identity;

import com.rowad.operations.BusinessRuleException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Shared transactional lock and post-change checks for identity administration. */
@Service
public final class AdministrationSafetyService {
    private final JdbcTemplate jdbc;
    private final AuthorizationPolicy authorization;

    public AdministrationSafetyService(JdbcTemplate jdbc, AuthorizationPolicy authorization) {
        this.jdbc = jdbc;
        this.authorization = authorization;
    }

    /** Must run inside the caller's transaction, before locking target users or roles. */
    public UUID lockAndAuthorize(String... requiredGrants) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Administration guard requires a transaction");
        }
        UUID managerRole = jdbc.queryForObject("SELECT id FROM app_role "
                + "WHERE code = 'SYSTEM_MANAGER' AND protected = true FOR UPDATE", UUID.class);
        AuthorizationPolicy.Actor actor = authorization.currentActor();
        for (String grant : requiredGrants) {
            authorization.requireProtectedManagerGrant(actor, grant);
        }
        return managerRole;
    }

    public void checkCanDeactivate(UUID targetId, UUID managerRole, boolean emergency) {
        if (hasRole(targetId, managerRole) && activeManagerCount(managerRole) <= 1) {
            throw lastManager();
        }
        if (!emergency) requireNoInProgressTasks(targetId);
    }

    public void checkRoleAssignment(UUID targetId, Set<UUID> before, Set<UUID> requested,
            UUID managerRole, boolean active) {
        if (!before.contains(managerRole) && requested.contains(managerRole)
                && managerHolderCount(managerRole) > 0) {
            throw BusinessRuleException.conflict("SYSTEM_MANAGER_SINGLE_ACCOUNT",
                    "دور مدير النظام مخصص لحساب واحد فقط.");
        }
        if (active && before.contains(managerRole) && !requested.contains(managerRole)
                && activeManagerCount(managerRole) <= 1) {
            throw lastManager();
        }
        if (!inProgressTaskNumbers(targetId).isEmpty()
                && !canExecuteTasks(grantsForRoles(requested))) {
            throw assignedTasks(targetId);
        }
    }

    public void checkNewUserRoles(Set<UUID> requested, UUID managerRole) {
        if (requested.contains(managerRole) && managerHolderCount(managerRole) > 0) {
            throw BusinessRuleException.conflict("SYSTEM_MANAGER_SINGLE_ACCOUNT",
                    "دور مدير النظام مخصص لحساب واحد فقط.");
        }
    }

    public void checkGrantReplacement(UUID roleId, Set<String> requested,
            UUID managerRole, List<UUID> affectedUsers) {
        if (!managerRole.equals(roleId) && requested.contains("refunds.confirm")) {
            throw BusinessRuleException.conflict("REFUND_MANAGER_ONLY",
                    "صلاحية الاسترداد محصورة بدور مدير النظام المحمي.");
        }
        if (!managerRole.equals(roleId) && requested.contains("orders.review")) {
            throw BusinessRuleException.conflict("REVIEW_MANAGER_ONLY",
                    "صلاحية مراجعة الأسعار محصورة بدور مدير النظام المحمي.");
        }
        if (!managerRole.equals(roleId) && requested.contains("complaints.read")) {
            throw BusinessRuleException.conflict("COMPLAINT_MANAGER_ONLY",
                    "صلاحية عرض الشكاوى محصورة بدور مدير النظام المحمي.");
        }
        if (managerRole.equals(roleId) && (!requested.contains("users.manage")
                || !requested.contains("roles.manage"))) {
            throw lastManager();
        }
        // This serializes grant removal with guarded user/role edits and gives
        // the later task-claim command a stable per-technician lock to share.
        affectedUsers.stream().distinct().sorted().forEach(userId -> jdbc.queryForObject(
                "SELECT id FROM app_user WHERE id = ? FOR UPDATE", UUID.class, userId));
        for (UUID userId : affectedUsers) {
            if (!inProgressTaskNumbers(userId).isEmpty()) {
                Set<String> effective = new HashSet<>(requested);
                effective.addAll(jdbc.query("SELECT DISTINCT rp.permission_key FROM user_role ur "
                        + "JOIN role_permission rp ON rp.role_id = ur.role_id "
                        + "WHERE ur.user_id = ? AND ur.role_id <> ?",
                        (row, index) -> row.getString(1), userId, roleId));
                if (!canExecuteTasks(effective)) throw assignedTasks(userId);
            }
        }
    }

    public void requireRoleUnassigned(UUID roleId) {
        Boolean assigned = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM user_role "
                + "WHERE role_id = ?)", Boolean.class, roleId);
        if (Boolean.TRUE.equals(assigned)) throw BusinessRuleException.conflict(
                "ROLE_ASSIGNED", "أزل تعيين الدور من المستخدمين أولاً.");
    }

    public void requireNoInProgressTasks(UUID userId) {
        if (!inProgressTaskNumbers(userId).isEmpty()) throw assignedTasks(userId);
    }

    private boolean hasRole(UUID userId, UUID roleId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM user_role "
                + "WHERE user_id = ? AND role_id = ?)", Boolean.class, userId, roleId));
    }

    private long activeManagerCount(UUID managerRole) {
        Long count = jdbc.queryForObject("SELECT count(*) FROM app_user u JOIN user_role ur "
                + "ON ur.user_id = u.id WHERE u.active = true AND ur.role_id = ?", Long.class,
                managerRole);
        return count == null ? 0 : count;
    }

    private long managerHolderCount(UUID managerRole) {
        Long count = jdbc.queryForObject("SELECT count(*) FROM user_role WHERE role_id = ?",
                Long.class, managerRole);
        return count == null ? 0 : count;
    }

    private Set<String> grantsForRoles(Set<UUID> roleIds) {
        if (roleIds.isEmpty()) return Set.of();
        String markers = String.join(",", java.util.Collections.nCopies(roleIds.size(), "?"));
        return Set.copyOf(jdbc.query("SELECT DISTINCT permission_key FROM role_permission "
                + "WHERE role_id IN (" + markers + ")", (row, index) -> row.getString(1),
                roleIds.toArray()));
    }

    private boolean canExecuteTasks(Set<String> grants) {
        return grants.contains("tasks.complete.assigned") && grants.contains("tasks.fail.assigned");
    }

    private List<String> inProgressTaskNumbers(UUID userId) {
        return jdbc.query("SELECT display_number FROM production_task WHERE "
                + "assigned_technician_id = ? AND status = 'IN_PROGRESS' "
                + "ORDER BY number_value", (row, index) -> row.getString(1), userId);
    }

    private BusinessRuleException assignedTasks(UUID userId) {
        return BusinessRuleException.conflict("ASSIGNED_TASKS_IN_PROGRESS",
                "يجب إغلاق المهام الجارية أولاً: " + String.join("، ", inProgressTaskNumbers(userId)));
    }

    private BusinessRuleException lastManager() {
        return BusinessRuleException.conflict("LAST_MANAGER_REQUIRED",
                "يجب الإبقاء على مدير نظام واحد على الأقل بصلاحيات الإدارة.");
    }
}

package com.rowad.identity;

import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Guarded identity mutations for future manager UI; no generic entity-write endpoint. */
@Service
public final class IdentityAdministrationService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final AuthorizationPolicy authorization;
    private final SessionRevocationService revocations;
    private final BusinessMutationInterceptor mutations;
    private final AdministrationSafetyService safety;

    public IdentityAdministrationService(JdbcTemplate jdbc, PlatformTransactionManager manager,
            AuthorizationPolicy authorization, SessionRevocationService revocations,
            BusinessMutationInterceptor mutations, AdministrationSafetyService safety) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
        this.authorization = authorization;
        this.revocations = revocations;
        this.mutations = mutations;
        this.safety = safety;
    }

    /** Emergency bypasses only the InProgress-task wait, never manager survival or provenance. */
    public void disable(UUID targetId, boolean emergency) {
        manager("users.manage");
        transactions.executeWithoutResult(status -> {
            mutations.admit();
            UUID managerRole = safety.lockAndAuthorize("users.manage");
            List<Boolean> active = jdbc.query("SELECT active FROM app_user WHERE id = ? FOR UPDATE",
                    (row, index) -> row.getBoolean(1), targetId);
            if (active.isEmpty()) throw missingUser();
            if (!active.getFirst()) return;
            safety.checkCanDeactivate(targetId, managerRole, emergency);
            jdbc.update("UPDATE app_user SET active = false WHERE id = ?", targetId);
            revocations.revoke(targetId);
        });
    }

    public void replaceUserRoles(UUID targetId, Set<UUID> requestedRoleIds) {
        manager("roles.manage");
        Set<UUID> requested = Set.copyOf(requestedRoleIds);
        transactions.executeWithoutResult(status -> {
            mutations.admit();
            UUID managerRole = safety.lockAndAuthorize("roles.manage");
            List<Boolean> active = jdbc.query("SELECT active FROM app_user WHERE id = ? FOR UPDATE",
                    (row, index) -> row.getBoolean(1), targetId);
            if (active.isEmpty()) throw missingUser();
            if (replaceUserRolesLocked(targetId, requested, managerRole, active.getFirst())) {
                revocations.revoke(targetId);
            }
        });
    }

    /** Caller holds the manager-role lock and the target user row lock. */
    boolean replaceUserRolesLocked(UUID targetId, Set<UUID> requested,
            UUID managerRole, boolean active) {
        Set<UUID> before = Set.copyOf(jdbc.query(
                "SELECT role_id FROM user_role WHERE user_id = ?",
                (row, index) -> row.getObject(1, UUID.class), targetId));
        if (before.equals(requested)) return false;
        for (UUID roleId : requested) {
            Boolean exists = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM app_role WHERE id = ?)",
                    Boolean.class, roleId);
            if (!Boolean.TRUE.equals(exists)) throw BusinessRuleException.invalidInput(
                    "UNKNOWN_ROLE", "أحد الأدوار المحددة غير موجود.");
        }
        safety.checkRoleAssignment(targetId, before, requested, managerRole, active);
        for (UUID roleId : before) {
            if (!requested.contains(roleId)) jdbc.update(
                    "DELETE FROM user_role WHERE user_id = ? AND role_id = ?", targetId, roleId);
        }
        for (UUID roleId : requested) {
            if (!before.contains(roleId)) jdbc.update("INSERT INTO user_role(id,user_id,role_id) "
                    + "VALUES (?,?,?)", UUID.randomUUID(), targetId, roleId);
        }
        return true;
    }

    public void replaceRoleGrants(UUID roleId, Set<String> requestedPermissionKeys) {
        manager("roles.manage");
        Set<String> requested = Set.copyOf(requestedPermissionKeys);
        transactions.executeWithoutResult(status -> {
            mutations.admit();
            UUID managerRole = safety.lockAndAuthorize("roles.manage");
            List<String> roles = jdbc.query("SELECT code FROM app_role WHERE id = ? FOR UPDATE",
                    (row, index) -> row.getString(1), roleId);
            if (roles.isEmpty()) throw BusinessRuleException.notFound("ROLE_NOT_FOUND",
                    "لم يتم العثور على الدور.");
            if (replaceRoleGrantsLocked(roleId, requested, managerRole))
                jdbc.update("UPDATE app_role SET version = version + 1 WHERE id = ?", roleId);
        });
    }

    /** Caller holds manager-role and target-role row locks in that order. */
    boolean replaceRoleGrantsLocked(UUID roleId, Set<String> requested, UUID managerRole) {
        if (!ImplementedPermissions.KEYS.containsAll(requested)) throw BusinessRuleException.invalidInput(
                "UNKNOWN_PERMISSION", "إحدى الصلاحيات المحددة غير منفذة في هذا الإصدار.");
        Set<String> before = Set.copyOf(jdbc.query(
                "SELECT permission_key FROM role_permission WHERE role_id = ?",
                (row, index) -> row.getString(1), roleId));
        if (before.equals(requested)) return false;
        for (String key : requested) {
            Boolean exists = jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM permission WHERE permission_key = ?)",
                    Boolean.class, key);
            if (!Boolean.TRUE.equals(exists)) throw BusinessRuleException.invalidInput(
                    "UNKNOWN_PERMISSION", "إحدى الصلاحيات المحددة غير موجودة.");
        }
        List<UUID> users = jdbc.query("SELECT user_id FROM user_role WHERE role_id = ?",
                (row, index) -> row.getObject(1, UUID.class), roleId);
        safety.checkGrantReplacement(roleId, requested, managerRole, users);
        for (String key : before) {
            if (!requested.contains(key)) jdbc.update("DELETE FROM role_permission "
                    + "WHERE role_id = ? AND permission_key = ?", roleId, key);
        }
        for (String key : requested) {
            if (!before.contains(key)) jdbc.update("INSERT INTO role_permission"
                    + "(id,role_id,permission_key) VALUES (?,?,?)",
                    UUID.randomUUID(), roleId, key);
        }
        for (UUID userId : users) revocations.revoke(userId);
        return true;
    }

    private AuthorizationPolicy.Actor manager(String grant) {
        AuthorizationPolicy.Actor actor = authorization.currentActor();
        authorization.requireProtectedManagerGrant(actor, grant);
        return actor;
    }

    private BusinessRuleException missingUser() {
        return BusinessRuleException.notFound("USER_NOT_FOUND", "لم يتم العثور على المستخدم.");
    }
}

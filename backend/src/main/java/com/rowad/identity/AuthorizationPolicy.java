package com.rowad.identity;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/** Resolves identity exclusively from the server-side security context and current database grants. */
@Component
public class AuthorizationPolicy {
    private final JdbcTemplate jdbc;

    public AuthorizationPolicy(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record Actor(UUID id, Set<String> grants, boolean protectedManager) {
        public Actor { grants = Set.copyOf(grants); }
        public boolean has(String permission) { return grants.contains(permission); }
    }

    public enum ReadScope { OWN, ALL }

    public Actor currentActor() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof SessionActor session)) {
            throw new AuthenticationCredentialsNotFoundException("No authenticated Rowad session");
        }
        record CredentialState(long authVersion, boolean mustChange) {}
        List<CredentialState> versions = jdbc.query(
                "SELECT auth_version, must_change_password FROM app_user WHERE id = ? AND active = true",
                (row, index) -> new CredentialState(row.getLong(1), row.getBoolean(2)), session.userId());
        if (versions.size() != 1 || versions.getFirst().authVersion() != session.authVersion()) {
            throw new AuthenticationCredentialsNotFoundException("Rowad session revoked");
        }
        if (versions.getFirst().mustChange()) {
            throw new AccessDeniedException("يجب تغيير كلمة المرور المؤقتة قبل استخدام النظام.");
        }
        Set<String> grants = Set.copyOf(jdbc.query(
                "SELECT DISTINCT rp.permission_key FROM user_role ur "
                + "JOIN role_permission rp ON rp.role_id = ur.role_id WHERE ur.user_id = ?",
                (row, index) -> row.getString(1), session.userId()));
        Boolean manager = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM user_role ur JOIN app_role r ON r.id = ur.role_id "
                + "WHERE ur.user_id = ? AND r.code = 'SYSTEM_MANAGER' AND r.protected = true)",
                Boolean.class, session.userId());
        return new Actor(session.userId(), grants, Boolean.TRUE.equals(manager));
    }

    public void requireGrant(Actor actor, String permission) {
        if (!actor.has(permission)) throw new AccessDeniedException("ليست لديك صلاحية لهذه العملية.");
    }

    public void requireProtectedManagerGrant(Actor actor, String permission) {
        if (!actor.protectedManager() || !actor.has(permission)) {
            throw new AccessDeniedException("هذه العملية مخصصة لمدير النظام المخول.");
        }
    }

    /** Refund commands must call this guard, never the grant-only helper. */
    public void requireRefundConfirmation(Actor actor) {
        requireProtectedManagerGrant(actor, "refunds.confirm");
    }

    public void requireInvoiceIssue(Actor actor, UUID creatorId) {
        if (!actor.has("invoices.issue.all") &&
                !(actor.has("invoices.issue.own") && actor.id().equals(creatorId))) {
            throw new AccessDeniedException("ليست لديك صلاحية إصدار فاتورة لهذا الطلب.");
        }
    }

    public boolean isCreator(Actor actor, UUID creatorId) { return actor.id().equals(creatorId); }

    public boolean isAssignedTechnician(Actor actor, UUID assigneeId) {
        return actor.id().equals(assigneeId);
    }

    public ReadScope orderReadScope(Actor actor) {
        return scope(actor, "orders.read.own", "orders.read.all");
    }

    public ReadScope taskReadScope(Actor actor) {
        return scope(actor, "tasks.read.own", "tasks.read.all");
    }

    public ReadScope documentReadScope(Actor actor) {
        return scope(actor, "documents.print.own", "documents.print.all");
    }

    private ReadScope scope(Actor actor, String own, String all) {
        if (actor.has(all)) return ReadScope.ALL;
        if (actor.has(own)) return ReadScope.OWN;
        throw new AccessDeniedException("ليست لديك صلاحية لعرض هذه البيانات.");
    }

    /** KB instruction 00.02: the owner approved explicit delegated report grants. */
    public void requireReportRead(Actor actor) {
        requireGrant(actor, "reports.read");
    }

    public void requireReportExport(Actor actor) {
        requireGrant(actor, "reports.export");
    }
}

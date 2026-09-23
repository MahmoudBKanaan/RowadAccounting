package com.rowad.shared.commands;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.AuthorizationPolicy.Actor;
import org.springframework.security.access.AccessDeniedException;

/** Stable backend-owned namespaces and minimum grants; resource checks remain caller-specific. */
public enum CommandOperation {
    ORDERS_CREATE("orders.create", "orders.create"),
    INVOICES_ISSUE("invoices.issue", "invoices.issue.own", "invoices.issue.all"),
    PAYMENTS_CONFIRM("payments.confirm", "payments.confirm"),
    REFUNDS_CONFIRM("refunds.confirm", "refunds.confirm"),
    TASKS_CREATE("tasks.create", "tasks.create"),
    TASKS_START("tasks.start", "tasks.start"),
    TASKS_COMPLETE("tasks.complete", "tasks.complete.assigned"),
    TASKS_FAIL("tasks.fail", "tasks.fail.assigned"),
    REPORTS_EXPORT("reports.export", "reports.export");

    private final String code;
    private final String ownOrOnlyGrant;
    private final String allGrant;

    CommandOperation(String code, String ownOrOnlyGrant) {
        this(code, ownOrOnlyGrant, null);
    }

    CommandOperation(String code, String ownOrOnlyGrant, String allGrant) {
        this.code = code;
        this.ownOrOnlyGrant = ownOrOnlyGrant;
        this.allGrant = allGrant;
    }

    public String code() { return code; }

    public boolean requiresTarget() {
        return this != ORDERS_CREATE && this != TASKS_CREATE && this != REPORTS_EXPORT;
    }

    public void requireMinimumGrant(AuthorizationPolicy policy, Actor actor) {
        if (this == REFUNDS_CONFIRM) {
            policy.requireProtectedManagerGrant(actor, ownOrOnlyGrant);
        } else if (!actor.has(ownOrOnlyGrant) && (allGrant == null || !actor.has(allGrant))) {
            throw new AccessDeniedException("ليست لديك صلاحية لهذه العملية.");
        }
    }
}

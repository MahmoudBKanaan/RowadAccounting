package com.rowad.identity;

import java.util.Set;

/** The released capability catalog; database rows alone cannot create a new API power. */
public final class ImplementedPermissions {
    private ImplementedPermissions() {}

    public static final Set<String> KEYS = Set.of(
            "orders.create", "orders.read.own", "orders.read.all", "orders.update.own",
            "orders.delete.own", "orders.review", "invoices.issue.own", "invoices.issue.all",
            "documents.print.own", "documents.print.all", "payments.confirm",
            "refunds.confirm", "tasks.create", "tasks.read.own", "tasks.read.all",
            "tasks.update.own", "tasks.delete.own", "tasks.start",
            "tasks.complete.assigned", "tasks.fail.assigned", "reports.read",
            "reports.export", "users.manage", "roles.manage", "catalog.manage",
            "settings.manage", "operations.read", "complaints.read", "audit.read");
}

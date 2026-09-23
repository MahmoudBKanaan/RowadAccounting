package com.rowad.notifications;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Rechecks live membership, grants and object ownership on each attempted send or replay. */
@Component
public class EventRecipientPolicy {
    private final JdbcTemplate jdbc;

    public EventRecipientPolicy(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional(readOnly = true)
    public boolean mayReceive(UUID userId, EventEnvelope event) {
        if (userId == null || event == null) return false;
        DomainEventWriter.Type type;
        try {
            type = DomainEventWriter.Type.valueOf(event.type());
        } catch (IllegalArgumentException | NullPointerException unknownType) {
            return false;
        }
        if (type == DomainEventWriter.Type.ORDER_DELETED
                || type == DomainEventWriter.Type.TASK_DELETED) {
            // The aggregate no longer exists. Current read-all users may
            // refresh their list; only the recorded creator can use own-read.
            if (event.recipientScope() != EventEnvelope.RecipientScope.OWNER
                    || event.ownerUserId() == null) return false;
            String own = type == DomainEventWriter.Type.TASK_DELETED
                    ? "tasks.read.own" : "orders.read.own";
            String all = type == DomainEventWriter.Type.TASK_DELETED
                    ? "tasks.read.all" : "orders.read.all";
            Boolean permitted = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM app_user u "
                    + "WHERE u.id=? AND u.active=true AND (EXISTS (SELECT 1 FROM user_role ur "
                    + "JOIN role_permission rp ON rp.role_id=ur.role_id WHERE ur.user_id=u.id "
                    + "AND rp.permission_key=?) OR (u.id=? AND EXISTS (SELECT 1 "
                    + "FROM user_role ur JOIN role_permission rp ON rp.role_id=ur.role_id "
                    + "WHERE ur.user_id=u.id AND rp.permission_key=?))))",
                    Boolean.class, userId, all, event.ownerUserId(), own);
            return Boolean.TRUE.equals(permitted);
        }
        String table;
        String entityPredicate = "entity.id = ?";
        String ownGrant;
        String allGrant;
        if (type == DomainEventWriter.Type.TASK_CREATED
                || type == DomainEventWriter.Type.TASK_UPDATED
                || type == DomainEventWriter.Type.TASK_STARTED
                || type == DomainEventWriter.Type.TASK_COMPLETED
                || type == DomainEventWriter.Type.TASK_FAILED) {
            table = "production_task";
            ownGrant = "tasks.read.own";
            allGrant = "tasks.read.all";
        } else {
            table = "sales_order";
            ownGrant = "orders.read.own";
            allGrant = "orders.read.all";
            if (type == DomainEventWriter.Type.INVOICE_ISSUED) {
                entityPredicate = "entity.id = (SELECT order_id FROM invoice WHERE id = ?)";
            }
        }
        // SQL identifiers are fixed literals above; all caller values are bound.
        String sql = "SELECT EXISTS (SELECT 1 FROM app_user u JOIN " + table
                + " entity ON " + entityPredicate + " WHERE u.id = ? AND u.active = true AND "
                + "((? = 'OWNER' AND (? = u.id OR EXISTS (SELECT 1 FROM user_role aur "
                + "JOIN role_permission arp ON arp.role_id=aur.role_id "
                + "WHERE aur.user_id=u.id AND arp.permission_key=?))) "
                + "OR (? = 'USER' AND ? = u.id) OR "
                + "(? = 'ROLE' AND EXISTS (SELECT 1 FROM user_role ur WHERE ur.user_id = u.id "
                + "AND ur.role_id = ?))) AND ("
                + "EXISTS (SELECT 1 FROM user_role ur JOIN role_permission rp "
                + "ON rp.role_id = ur.role_id WHERE ur.user_id = u.id AND rp.permission_key = ?) "
                + "OR (entity.created_by = u.id AND EXISTS (SELECT 1 FROM user_role ur "
                + "JOIN role_permission rp ON rp.role_id = ur.role_id "
                + "WHERE ur.user_id = u.id AND rp.permission_key = ?))))";
        Boolean permitted = jdbc.queryForObject(sql, Boolean.class, event.entityId(), userId,
                event.recipientScope().name(), event.ownerUserId(), allGrant,
                event.recipientScope().name(), event.recipientUserId(),
                event.recipientScope().name(), event.recipientRoleId(), allGrant, ownGrant);
        return Boolean.TRUE.equals(permitted);
    }
}

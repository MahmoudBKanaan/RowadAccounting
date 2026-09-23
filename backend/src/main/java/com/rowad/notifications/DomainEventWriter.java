package com.rowad.notifications;

import com.rowad.operations.BusinessMutationInterceptor;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Call from the same transaction that changes the business aggregate. */
@Component
public class DomainEventWriter {
    private final JdbcTemplate jdbc;
    private final BusinessMutationInterceptor mutationBarrier;

    public DomainEventWriter(JdbcTemplate jdbc, BusinessMutationInterceptor mutationBarrier) {
        this.jdbc = jdbc;
        this.mutationBarrier = mutationBarrier;
    }

    public enum Type {
        TASK_CREATED, TASK_UPDATED, TASK_DELETED, TASK_STARTED, TASK_COMPLETED, TASK_FAILED,
        ORDER_CREATED, ORDER_UPDATED, ORDER_DELETED, INVOICE_ISSUED,
        ORDER_PAID, ORDER_REFUNDED
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long write(Type type, UUID entityId, long entityVersion, UUID ownerUserId,
            EventEnvelope.RecipientScope scope, UUID recipientUserId, UUID recipientRoleId) {
        mutationBarrier.admit();
        if (type == null || entityId == null || entityVersion < 0 || scope == null) {
            throw new IllegalArgumentException("Invalid event identity");
        }
        boolean valid = switch (scope) {
            case OWNER -> ownerUserId != null && recipientUserId == null && recipientRoleId == null;
            case USER -> recipientUserId != null && recipientRoleId == null;
            case ROLE -> recipientRoleId != null && recipientUserId == null;
        };
        if (!valid) throw new IllegalArgumentException("Invalid event recipient scope");
        // PostgreSQL's AFTER INSERT trigger creates the outbox row atomically.
        Long id = jdbc.queryForObject("INSERT INTO domain_event (event_type, entity_id, "
                + "entity_version, owner_user_id, recipient_scope, recipient_user_id, "
                + "recipient_role_id) VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING event_id",
                Long.class, type.name(), entityId, entityVersion, ownerUserId,
                scope.name(), recipientUserId, recipientRoleId);
        return id.longValue();
    }
}

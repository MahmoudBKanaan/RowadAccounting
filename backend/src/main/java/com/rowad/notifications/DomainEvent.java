package com.rowad.notifications;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Immutable
@Table(name = "domain_event")
public class DomainEvent {
    @Id @Column(name = "event_id") private Long eventId;
    @Column(name = "event_type", nullable = false, length = 80) private String eventType;
    @Column(name = "entity_id", nullable = false) private UUID entityId;
    @Column(name = "entity_version", nullable = false) private long entityVersion;
    @Column(name = "owner_user_id") private UUID ownerUserId;
    @Column(name = "recipient_scope", nullable = false, length = 5) private String recipientScope;
    @Column(name = "recipient_user_id") private UUID recipientUserId;
    @Column(name = "recipient_role_id") private UUID recipientRoleId;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb") private Map<String, Object> payload;
    @Column(name = "created_at", nullable = false) private Instant createdAt;

    protected DomainEvent() {}

    public Long getEventId() { return eventId; }
    public UUID getEntityId() { return entityId; }
    public long getEntityVersion() { return entityVersion; }
}

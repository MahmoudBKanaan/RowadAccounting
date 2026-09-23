package com.rowad.operations;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "idempotency_record")
public class IdempotencyRecord {
    @Id private UUID id;
    @Column(name = "actor_user_id", nullable = false) private UUID actorUserId;
    @Column(nullable = false, length = 64) private String operation;
    @Column(name = "idempotency_key", nullable = false, length = 128) private String idempotencyKey;
    @Column(name = "request_hash", nullable = false, length = 64) private String requestHash;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 11) private IdempotencyState state;
    @Column(name = "resource_id") private UUID resourceId;
    @Column(name = "result_code") private Short resultCode;
    @Column(name = "result_location", length = 255) private String resultLocation;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "response_body", columnDefinition = "jsonb")
    private Map<String, Object> responseBody;
    @Column(name = "completed_at") private Instant completedAt;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "expires_at", nullable = false) private Instant expiresAt;

    protected IdempotencyRecord() {}

    public UUID getId() { return id; }
    public UUID getActorUserId() { return actorUserId; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public IdempotencyState getState() { return state; }
}

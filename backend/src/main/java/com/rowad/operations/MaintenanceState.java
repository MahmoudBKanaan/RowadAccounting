package com.rowad.operations;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "maintenance_state")
public class MaintenanceState {
    @Id @Column(name = "singleton_id") private short singletonId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12) private MaintenancePhase phase;
    @Column(name = "business_writes_blocked", nullable = false) private boolean businessWritesBlocked;
    @Column(name = "lease_token") private UUID leaseToken;
    @Column(name = "owner_id", length = 128) private String ownerId;
    @Column(name = "heartbeat_at") private Instant heartbeatAt;
    @Column(name = "lease_expires_at") private Instant leaseExpiresAt;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;
    @Version @Column(nullable = false) private long version;

    protected MaintenanceState() {}

    public MaintenancePhase getPhase() { return phase; }
    public boolean isBusinessWritesBlocked() { return businessWritesBlocked; }
}

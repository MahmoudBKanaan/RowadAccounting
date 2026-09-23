package com.rowad.tasks;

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
@Table(name = "production_task")
public class ProductionTask {
    @Id private UUID id;
    @Column(name = "number_value", nullable = false) private long numberValue;
    @Column(name = "display_number", nullable = false, length = 10,
            insertable = false, updatable = false)
    private String displayNumber;
    @Column(name = "created_by", nullable = false) private UUID createdBy;
    @Column(nullable = false, length = 200) private String title;
    @Column(length = 5000) private String description;
    @Column(length = 2000) private String conditions;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 11) private TaskStatus status;
    @Column(name = "assigned_technician_id") private UUID assignedTechnicianId;
    @Column(name = "started_at") private Instant startedAt;
    @Column(name = "ended_at") private Instant endedAt;
    @Column(name = "failure_reason", length = 2000) private String failureReason;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;
    @Version @Column(nullable = false) private long version;

    protected ProductionTask() {}

    public UUID getId() { return id; }
    public String getDisplayNumber() { return displayNumber; }
    public UUID getCreatedBy() { return createdBy; }
    public UUID getAssignedTechnicianId() { return assignedTechnicianId; }
    public TaskStatus getStatus() { return status; }
    public long getVersion() { return version; }
}

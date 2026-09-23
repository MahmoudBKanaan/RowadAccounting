package com.rowad.documents;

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
@Table(name = "document_job")
public class DocumentJob {
    @Id private UUID id;
    @Column(name = "invoice_id") private UUID invoiceId;
    @Column(name = "receipt_id") private UUID receiptId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 9) private DocumentJobState state;
    @Column(nullable = false) private int attempts;
    @Column(name = "next_attempt_at") private Instant nextAttemptAt;
    @Column(name = "claimed_at") private Instant claimedAt;
    @Column(name = "claim_token") private UUID claimToken;
    @Column(name = "lease_expires_at") private Instant leaseExpiresAt;
    @Column(name = "worker_id", length = 64) private String workerId;
    @Column(name = "last_error_code", length = 100) private String lastErrorCode;
    @Column(name = "completed_at") private Instant completedAt;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;
    @Version @Column(nullable = false) private long version;

    protected DocumentJob() {}

    public UUID getId() { return id; }
    public DocumentJobState getState() { return state; }
}

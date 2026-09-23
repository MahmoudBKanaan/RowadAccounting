package com.rowad.reporting;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "report_job")
public class ReportJob {
    @Id private UUID id;
    @Column(name = "requester_id", nullable = false) private UUID requesterId;
    @Enumerated(EnumType.STRING)
    @Column(name = "report_type", nullable = false, length = 36) private ReportType reportType;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "filters_json", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> filtersJson;
    @Column(name = "as_of", nullable = false) private Instant asOf;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 9) private ReportJobState state;
    @Column(nullable = false) private int attempts;
    @Column(name = "progress_pct", nullable = false) private short progressPct;
    @Column(name = "next_attempt_at") private Instant nextAttemptAt;
    @Column(name = "claimed_at") private Instant claimedAt;
    @Column(name = "claim_token") private UUID claimToken;
    @Column(name = "lease_expires_at") private Instant leaseExpiresAt;
    @Column(name = "worker_id", length = 64) private String workerId;
    @Column(name = "last_error_code", length = 100) private String lastErrorCode;
    @Column(name = "result_storage_key") private UUID resultStorageKey;
    @Column(name = "result_sha256", length = 64) private String resultSha256;
    @Column(name = "result_byte_size") private Long resultByteSize;
    @Column(name = "result_part_count") private Integer resultPartCount;
    @Column(name = "result_media_type", length = 32) private String resultMediaType;
    @Column(name = "completed_at") private Instant completedAt;
    @Column(name = "expires_at") private Instant expiresAt;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;
    @Version @Column(nullable = false) private long version;

    protected ReportJob() {}

    public UUID getId() { return id; }
    public UUID getRequesterId() { return requesterId; }
    public ReportJobState getState() { return state; }
}

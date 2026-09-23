package com.rowad.reporting;

import com.rowad.operations.BusinessMutationInterceptor;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Fenced, durable transitions for exports built from the saved dataset. */
@Repository
public class ReportJobRepository {
    static final int MAX_ATTEMPTS = 5;
    private static final int LEASE_SECONDS = 180;
    private final JdbcTemplate jdbc;
    private final BusinessMutationInterceptor mutation;
    private final TransactionTemplate transactions;

    public ReportJobRepository(JdbcTemplate jdbc, BusinessMutationInterceptor mutation,
            PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.mutation = mutation;
        this.transactions = new TransactionTemplate(manager);
    }

    public record Claim(UUID id, UUID token, int attempts) {}
    private record Candidate(UUID id, int attempts, boolean datasetAvailable) {}
    public record View(UUID id, UUID requesterId, String reportType, String state,
            int progressPct, int attempts, String errorCode, Instant asOf, Instant createdAt,
            Instant completedAt, Instant expiresAt, UUID storageKey, String mediaType,
            long byteSize, String sha256, int partCount) {}
    public record Expired(UUID storageKey, String mediaType) {}

    public Claim claimNext(String workerId) {
        if (workerId == null || !workerId.matches("[A-Za-z0-9._-]{1,64}"))
            throw new IllegalArgumentException("Invalid report worker identifier");
        return transactions.execute(ignored -> {
            mutation.admit();
            List<Candidate> rows = jdbc.query("SELECT j.id,j.attempts,EXISTS ("
                    + "SELECT 1 FROM report_job_dataset d WHERE d.job_id=j.id "
                    + "AND d.discard_after>clock_timestamp()) FROM report_job j "
                    + "WHERE ((j.state IN ('PENDING','RETRY') AND j.next_attempt_at<=clock_timestamp()) "
                    + "OR (j.state='RUNNING' AND j.lease_expires_at<=clock_timestamp())) "
                    + "ORDER BY j.created_at,j.id LIMIT 1 FOR UPDATE OF j SKIP LOCKED",
                    (rs, i) -> new Candidate(rs.getObject(1, UUID.class), rs.getInt(2),
                            rs.getBoolean(3)));
            if (rows.isEmpty()) return null;
            Candidate selected = rows.getFirst();
            if (selected.attempts() >= MAX_ATTEMPTS || !selected.datasetAvailable()) {
                terminalFailure(selected.id(), selected.datasetAvailable()
                        ? "REPORT_INTERRUPTED" : "REPORT_DATASET_EXPIRED");
                return null;
            }
            UUID token = UUID.randomUUID();
            jdbc.update("UPDATE report_job SET state='RUNNING',attempts=attempts+1,"
                    + "progress_pct=0,next_attempt_at=NULL,claimed_at=clock_timestamp(),"
                    + "claim_token=?,lease_expires_at=clock_timestamp()+(? * INTERVAL '1 second'),"
                    + "worker_id=?,last_error_code=NULL,updated_at=clock_timestamp(),version=version+1 "
                    + "WHERE id=?", token, LEASE_SECONDS, workerId, selected.id());
            return new Claim(selected.id(), token, selected.attempts() + 1);
        });
    }

    public boolean progress(Claim claim, int percentage) {
        if (percentage < 0 || percentage >= 100) throw new IllegalArgumentException("Progress out of range");
        return transactions.execute(ignored -> {
            mutation.admit();
            return jdbc.update("UPDATE report_job SET progress_pct=GREATEST(progress_pct,?),"
                    + "lease_expires_at=clock_timestamp()+(? * INTERVAL '1 second'),"
                    + "updated_at=clock_timestamp(),version=version+1 WHERE id=? "
                    + "AND state='RUNNING' AND claim_token=? AND lease_expires_at>clock_timestamp()",
                    percentage, LEASE_SECONDS, claim.id(), claim.token()) == 1;
        });
    }

    public boolean complete(Claim claim, UUID storageKey, ReportPdfWriter.Result result) {
        if (storageKey == null || result.byteSize() <= 0 || result.partCount() <= 0
                || !result.sha256().matches("[0-9a-f]{64}")
                || !("application/pdf".equals(result.mediaType())
                || "application/zip".equals(result.mediaType())))
            throw new IllegalArgumentException("Invalid report artifact");
        return transactions.execute(ignored -> {
            mutation.admit();
            return jdbc.update("UPDATE report_job SET state='READY',progress_pct=100,"
                    + "claim_token=NULL,lease_expires_at=NULL,worker_id=NULL,next_attempt_at=NULL,"
                    + "result_storage_key=?,result_sha256=?,result_byte_size=?,result_part_count=?,"
                    + "result_media_type=?,completed_at=CURRENT_TIMESTAMP,"
                    + "expires_at=CURRENT_TIMESTAMP+INTERVAL '24 hours',"
                    + "updated_at=clock_timestamp(),version=version+1 WHERE id=? AND state='RUNNING' "
                    + "AND claim_token=? AND lease_expires_at>clock_timestamp()",
                    storageKey, result.sha256(), result.byteSize(), result.partCount(),
                    result.mediaType(), claim.id(), claim.token()) == 1;
        });
    }

    public boolean fail(Claim claim, String code) {
        if (code == null || !code.matches("[A-Z][A-Z0-9_]{2,63}"))
            throw new IllegalArgumentException("Invalid report error code");
        return transactions.execute(ignored -> {
            mutation.admit();
            boolean exhausted = claim.attempts() >= MAX_ATTEMPTS;
            int delay = switch (claim.attempts()) {
                case 1 -> 5; case 2 -> 30; case 3 -> 120; default -> 600;
            };
            return jdbc.update("UPDATE report_job SET state=?,progress_pct=0,claim_token=NULL,"
                    + "lease_expires_at=NULL,worker_id=NULL,"
                    + "next_attempt_at=CASE WHEN ? THEN NULL ELSE clock_timestamp()"
                    + "+(? * INTERVAL '1 second') END,"
                    + "completed_at=CASE WHEN ? THEN clock_timestamp() ELSE NULL END,"
                    + "last_error_code=?,updated_at=clock_timestamp(),version=version+1 "
                    + "WHERE id=? AND state='RUNNING' AND claim_token=?",
                    exhausted ? "FAILED" : "RETRY", exhausted, delay, exhausted, code,
                    claim.id(), claim.token()) == 1;
        });
    }

    private void terminalFailure(UUID id, String code) {
        jdbc.update("UPDATE report_job SET state='FAILED',progress_pct=0,next_attempt_at=NULL,"
                + "claim_token=NULL,lease_expires_at=NULL,worker_id=NULL,"
                + "completed_at=clock_timestamp(),updated_at=clock_timestamp(),"
                + "last_error_code=?,version=version+1 WHERE id=?", code, id);
    }

    public View view(UUID id, UUID requester) {
        List<View> rows = jdbc.query("SELECT id,requester_id,report_type,state,progress_pct,attempts,"
                + "last_error_code,as_of,created_at,completed_at,expires_at,result_storage_key,"
                + "result_media_type,result_byte_size,result_sha256,result_part_count "
                + "FROM report_job WHERE id=? AND requester_id=?", (rs, i) -> new View(
                rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getString(4), rs.getInt(5), rs.getInt(6), rs.getString(7),
                rs.getTimestamp(8).toInstant(), rs.getTimestamp(9).toInstant(),
                rs.getTimestamp(10) == null ? null : rs.getTimestamp(10).toInstant(),
                rs.getTimestamp(11) == null ? null : rs.getTimestamp(11).toInstant(),
                rs.getObject(12, UUID.class), rs.getString(13), rs.getLong(14),
                rs.getString(15), rs.getInt(16)), id, requester);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public List<Expired> expireReady(int limit) {
        if (limit < 1 || limit > 200) throw new IllegalArgumentException("Invalid cleanup bound");
        return transactions.execute(ignored -> {
            mutation.admit();
            List<Expired> rows = jdbc.query("SELECT result_storage_key,result_media_type "
                    + "FROM report_job WHERE state='READY' AND expires_at<=clock_timestamp() "
                    + "ORDER BY expires_at,id LIMIT ? FOR UPDATE SKIP LOCKED",
                    (rs, i) -> new Expired(rs.getObject(1, UUID.class), rs.getString(2)), limit);
            for (Expired row : rows) jdbc.update("UPDATE report_job SET state='EXPIRED',"
                    + "result_storage_key=NULL,result_sha256=NULL,result_byte_size=NULL,"
                    + "result_part_count=NULL,result_media_type=NULL,expires_at=NULL,"
                    + "updated_at=clock_timestamp(),version=version+1 WHERE result_storage_key=?",
                    row.storageKey());
            return rows;
        });
    }

    public boolean isReferenced(UUID key) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM report_job "
                + "WHERE (state='READY' AND result_storage_key=?) "
                + "OR (state='RUNNING' AND claim_token=?))", Boolean.class, key, key));
    }
}

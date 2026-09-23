package com.rowad.documents;

import com.rowad.operations.BusinessRuleException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Durable claims and PDF-cache-only writes for existing invoice/receipt rows. */
@Repository
public class DocumentRepository {
    public static final int MAX_AUTOMATIC_ATTEMPTS = 5;
    private static final int LEASE_SECONDS = 180; // greater than the 90-second renderer deadline
    private static final int MAX_STORED_PDF_BYTES = 10_000_000; // database CHECK bound
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public DocumentRepository(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
    }

    public enum Kind {
        INVOICE("invoice", "invoice_id"), RECEIPT("receipt", "receipt_id");
        private final String table;
        private final String jobColumn;
        Kind(String table, String jobColumn) { this.table = table; this.jobColumn = jobColumn; }
    }

    public record Claim(UUID jobId, Kind kind, UUID documentId, UUID token, int attempts) {}
    private record Candidate(UUID jobId, UUID invoiceId, UUID receiptId, int attempts) {
        Kind kind() { return invoiceId != null ? Kind.INVOICE : Kind.RECEIPT; }
        UUID documentId() { return invoiceId != null ? invoiceId : receiptId; }
    }

    public Claim claimNext(String workerId) {
        if (workerId == null || !workerId.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IllegalArgumentException("Invalid document worker identifier");
        }
        return transactions.execute(ignored -> {
            List<Candidate> candidates = jdbc.query("SELECT id,invoice_id,receipt_id,attempts "
                    + "FROM document_job WHERE ((state IN ('PENDING','RETRY') "
                    + "AND next_attempt_at <= clock_timestamp()) OR (state='RUNNING' "
                    + "AND lease_expires_at <= clock_timestamp())) "
                    + "ORDER BY created_at,id LIMIT 1 FOR UPDATE SKIP LOCKED",
                    (row, index) -> new Candidate(row.getObject(1, UUID.class),
                            row.getObject(2, UUID.class), row.getObject(3, UUID.class),
                            row.getInt(4)));
            if (candidates.isEmpty()) return null;
            Candidate candidate = candidates.getFirst();
            if (candidate.attempts() >= MAX_AUTOMATIC_ATTEMPTS) {
                // A process died during its last allowed attempt. Retain the issued
                // document and expose an explicit retry, never allocate another number.
                updateDocumentFailure(candidate.kind(), candidate.documentId(),
                        "RENDER_INTERRUPTED");
                jdbc.update("UPDATE document_job SET state='FAILED',next_attempt_at=NULL,"
                        + "claim_token=NULL,lease_expires_at=NULL,worker_id=NULL,"
                        + "last_error_code='RENDER_INTERRUPTED',completed_at=clock_timestamp(),"
                        + "updated_at=clock_timestamp(),version=version+1 WHERE id=?",
                        candidate.jobId());
                return null;
            }
            UUID token = UUID.randomUUID();
            int changed = jdbc.update("UPDATE document_job SET state='RUNNING',attempts=attempts+1,"
                    + "next_attempt_at=NULL,claimed_at=clock_timestamp(),claim_token=?,"
                    + "lease_expires_at=clock_timestamp() + (? * INTERVAL '1 second'),"
                    + "worker_id=?,last_error_code=NULL,updated_at=clock_timestamp(),"
                    + "version=version+1 WHERE id=?", token, LEASE_SECONDS, workerId,
                    candidate.jobId());
            if (changed != 1) throw new IllegalStateException("Document claim changed concurrently");
            return new Claim(candidate.jobId(), candidate.kind(), candidate.documentId(), token,
                    candidate.attempts() + 1);
        });
    }

    public boolean complete(Claim claim, byte[] pdf, String checksum) {
        if (pdf == null || pdf.length < 8 || pdf.length > MAX_STORED_PDF_BYTES
                || checksum == null || !checksum.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid document PDF cache");
        }
        return transactions.execute(ignored -> {
            if (!ownsClaim(claim)) return false;
            int changed = jdbc.update("UPDATE " + claim.kind().table + " SET pdf_bytes=?,"
                    + "pdf_sha256=?,render_state='READY',render_error_code=NULL,"
                    + "render_attempts=render_attempts+1,rendered_at=clock_timestamp() "
                    + "WHERE id=? AND render_state <> 'READY'", pdf, checksum,
                    claim.documentId());
            if (changed != 1) throw new IllegalStateException("Document cache not writable");
            jdbc.update("UPDATE document_job SET state='SUCCEEDED',claim_token=NULL,"
                    + "lease_expires_at=NULL,worker_id=NULL,next_attempt_at=NULL,"
                    + "last_error_code=NULL,completed_at=clock_timestamp(),"
                    + "updated_at=clock_timestamp(),version=version+1 WHERE id=?",
                    claim.jobId());
            return true;
        });
    }

    public boolean fail(Claim claim, String safeErrorCode) {
        if (safeErrorCode == null || !safeErrorCode.matches("[A-Z][A-Z0-9_]{2,63}")) {
            throw new IllegalArgumentException("Unsafe renderer error code");
        }
        return transactions.execute(ignored -> {
            if (!ownsClaim(claim)) return false;
            updateDocumentFailure(claim.kind(), claim.documentId(), safeErrorCode);
            boolean exhausted = claim.attempts() >= MAX_AUTOMATIC_ATTEMPTS;
            int delay = switch (claim.attempts()) {
                case 1 -> 5; case 2 -> 30; case 3 -> 120; default -> 600;
            };
            jdbc.update("UPDATE document_job SET state=?,claim_token=NULL,"
                    + "lease_expires_at=NULL,worker_id=NULL,"
                    + "next_attempt_at=CASE WHEN ? THEN NULL ELSE clock_timestamp() "
                    + "+ (? * INTERVAL '1 second') END,"
                    + "completed_at=CASE WHEN ? THEN clock_timestamp() ELSE NULL END,"
                    + "last_error_code=?,updated_at=clock_timestamp(),version=version+1 "
                    + "WHERE id=?", exhausted ? "FAILED" : "RETRY", exhausted, delay,
                    exhausted, safeErrorCode, claim.jobId());
            return true;
        });
    }

    private void updateDocumentFailure(Kind kind, UUID id, String code) {
        jdbc.update("UPDATE " + kind.table + " SET render_state='FAILED',"
                + "render_error_code=?,render_attempts=render_attempts+1 "
                + "WHERE id=? AND render_state <> 'READY'", code, id);
    }

    private boolean ownsClaim(Claim claim) {
        List<UUID> owned = jdbc.query("SELECT claim_token FROM document_job WHERE id=? "
                + "AND state='RUNNING' FOR UPDATE", (row, index) ->
                row.getObject(1, UUID.class), claim.jobId());
        return owned.size() == 1 && claim.token().equals(owned.getFirst());
    }

    public record View(UUID documentId, Kind kind, String number, UUID creatorId,
            String renderState, String jobState, int attempts, Instant nextAttemptAt) {}

    public View view(Kind kind, UUID documentId, boolean lock) {
        String query = "SELECT d.id,d.number,o.created_by,d.render_state,j.state,j.attempts,"
                + "j.next_attempt_at FROM " + kind.table + " d "
                + "JOIN sales_order o ON o.id=d.order_id "
                + "JOIN document_job j ON j." + kind.jobColumn + "=d.id "
                + "WHERE d.id=?" + (lock ? " FOR UPDATE OF j" : "");
        List<View> rows = jdbc.query(query, (row, index) -> new View(
                row.getObject(1, UUID.class), kind, row.getString(2),
                row.getObject(3, UUID.class), row.getString(4), row.getString(5),
                row.getInt(6), row.getTimestamp(7) == null ? null
                        : row.getTimestamp(7).toInstant()), documentId);
        if (rows.isEmpty()) throw BusinessRuleException.notFound("NOT_FOUND",
                "لم يتم العثور على المورد المطلوب.");
        return rows.getFirst();
    }

    /** Operator retry reuses the one existing job and resets only its retry-cycle count. */
    public void retryFailed(Kind kind, UUID documentId) {
        int changed = jdbc.update("UPDATE document_job SET state='PENDING',attempts=0,"
                + "next_attempt_at=clock_timestamp(),claimed_at=NULL,claim_token=NULL,"
                + "lease_expires_at=NULL,worker_id=NULL,last_error_code=NULL,completed_at=NULL,"
                + "updated_at=clock_timestamp(),version=version+1 WHERE " + kind.jobColumn
                + "=? AND state='FAILED'", documentId);
        if (changed != 1) throw BusinessRuleException.conflict("RENDER_RETRY_UNAVAILABLE",
                "إعادة تجهيز الملف غير متاحة في حالته الحالية.");
    }
}

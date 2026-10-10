package com.rowad.tasks.files;

import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.operations.LocalWorkRegistry;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Bounded, durable cleanup. Every physical delete is keyed by a DB-owned UUID. */
@Component
public class FileCleanupWorker {
    private static final Logger LOG = LoggerFactory.getLogger(FileCleanupWorker.class);
    private static final int BATCH = 128;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final BusinessMutationInterceptor mutations;
    private final LocalWorkRegistry localWork;
    private final TemporaryUploadService uploads;
    private final FileStore files;
    private final Clock clock;

    public record Summary(int expiredUploads, int processedJobs) {}
    private record Temporary(UUID id, UUID stagingKey, UUID finalKey, UUID fileId,
            String state) {}
    private record Job(UUID id, UUID key, String kind) {}
    private record ObjectRef(UUID id, UUID storageKey) {}

    public FileCleanupWorker(JdbcTemplate jdbc, TransactionTemplate transactions,
            BusinessMutationInterceptor mutations, LocalWorkRegistry localWork,
            TemporaryUploadService uploads, FileStore files, Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.mutations = mutations;
        this.localWork = localWork;
        this.uploads = uploads;
        this.files = files;
        this.clock = clock;
    }

    @Scheduled(initialDelayString = "${rowad.files.cleanup-initial-ms:10000}",
            fixedDelayString = "${rowad.files.cleanup-poll-ms:60000}",
            scheduler = "fileCleanupScheduler")
    public void scheduled() { runOnce(); }

    public Summary runOnce() {
        LocalWorkRegistry.Ticket ticket = localWork.tryEnter();
        if (ticket == null) return new Summary(0, 0);
        try (ticket) {
            int expired = 0;
            int processed = 0;
            try {
                expired = transactions.execute(status -> {
                    int count = expireBatch();
                    queueExpiredTaskFiles();
                    return count;
                });
                for (int index = 0; index < BATCH; index++) {
                    Boolean found;
                    try {
                        found = transactions.execute(status -> processOneJob());
                    } catch (CleanupIoFailure failure) {
                        transactions.executeWithoutResult(status -> {
                            mutations.admit();
                            jdbc.update("UPDATE file_cleanup_job SET attempts=attempts+1,"
                                    + "not_before=?,last_error='FILESYSTEM' WHERE id=?",
                                    Timestamp.from(clock.instant().plus(1, ChronoUnit.MINUTES)),
                                    failure.jobId);
                        });
                        LOG.warn("Deferred file cleanup after storage failure");
                        found = true;
                    }
                    if (!Boolean.TRUE.equals(found)) break;
                    processed++;
                }
            } catch (BusinessRuleException unavailable) {
                if (!"LOCAL_MAINTENANCE".equals(unavailable.code())) throw unavailable;
            }
            return new Summary(expired, processed);
        }
    }

    /** Called inside an eligible task-delete transaction, before its commit. */
    public void queueTaskFiles(UUID taskId) {
        mutations.admit();
        List<UUID> keys = jdbc.query("SELECT DISTINCT f.storage_key FROM task_attachment a "
                + "JOIN file_object f ON f.id=a.file_id WHERE a.task_id=?",
                (row, index) -> row.getObject(1, UUID.class), taskId);
        for (UUID key : keys) enqueue("FINAL", key);
    }

    /** Desired-list replacement queues only blobs no longer retained by this task. */
    public void queueRemovedFiles(java.util.Set<UUID> fileIds) {
        mutations.admit();
        for (UUID fileId : fileIds) {
            List<UUID> keys = jdbc.query("SELECT storage_key FROM file_object WHERE id=?",
                    (row, index) -> row.getObject(1, UUID.class), fileId);
            if (!keys.isEmpty()) enqueue("FINAL", keys.getFirst());
        }
    }

    private int expireBatch() {
        mutations.admit();
        Instant now = clock.instant();
        List<Temporary> expired = jdbc.query("SELECT id,storage_key,final_storage_key,file_id,state "
                + "FROM temporary_upload WHERE expires_at<=? ORDER BY expires_at,id "
                + "LIMIT ? FOR UPDATE SKIP LOCKED",
                (row, index) -> new Temporary(row.getObject(1, UUID.class),
                        row.getObject(2, UUID.class), row.getObject(3, UUID.class),
                        row.getObject(4, UUID.class), row.getString(5)),
                Timestamp.from(now), BATCH);
        int removed = 0;
        for (Temporary row : expired) {
            if ("STAGING".equals(row.state()) && uploads.isStagingActive(row.id())) continue;
            ObjectRef object = null;
            if (row.fileId() != null) {
                List<ObjectRef> objects = jdbc.query("SELECT id,storage_key FROM file_object "
                        + "WHERE id=? FOR UPDATE", (result, index) -> new ObjectRef(
                                result.getObject(1, UUID.class), result.getObject(2, UUID.class)),
                        row.fileId());
                if (!objects.isEmpty()) object = objects.getFirst();
            }
            boolean retained = object != null && hasAttachment(object.id());
            jdbc.update("DELETE FROM temporary_upload WHERE id=?", row.id());
            enqueue("STAGING", row.stagingKey());
            if (!retained) {
                if (object != null) jdbc.update("DELETE FROM file_object WHERE id=?", object.id());
                UUID finalKey = object == null ? row.finalKey() : object.storageKey();
                if (finalKey != null) enqueue("FINAL", finalKey);
            }
            removed++;
        }
        return removed;
    }

    private boolean processOneJob() {
        mutations.admit();
        List<Job> due = jdbc.query("SELECT id,storage_key,kind FROM file_cleanup_job "
                + "WHERE not_before<=? ORDER BY not_before,created_at,id "
                + "LIMIT 1 FOR UPDATE SKIP LOCKED", (row, index) -> new Job(
                        row.getObject(1, UUID.class), row.getObject(2, UUID.class),
                        row.getString(3)), Timestamp.from(clock.instant()));
        if (due.isEmpty()) return false;
        Job job = due.getFirst();
        if ("STAGING".equals(job.kind())) {
            Long owners = jdbc.queryForObject("SELECT count(*) FROM temporary_upload "
                    + "WHERE storage_key=?", Long.class, job.key());
            if (owners != null && owners > 0) { defer(job, "ACTIVE_OWNER"); return true; }
            try { files.deleteStaging(job.key()); }
            catch (IOException ex) { retry(job); return true; }
            jdbc.update("DELETE FROM file_cleanup_job WHERE id=?", job.id());
            return true;
        }
        if (!"FINAL".equals(job.kind())) throw new IllegalStateException("Invalid cleanup kind");
        List<ObjectRef> objects = jdbc.query("SELECT id,storage_key FROM file_object "
                + "WHERE storage_key=?", (row, index) -> new ObjectRef(
                        row.getObject(1, UUID.class), row.getObject(2, UUID.class)), job.key());
        UUID objectId = objects.isEmpty() ? null : objects.getFirst().id();
        List<UUID> owners = jdbc.query("SELECT id FROM temporary_upload "
                + "WHERE final_storage_key=? OR file_id=? FOR UPDATE",
                (row, index) -> row.getObject(1, UUID.class), job.key(), objectId);
        if (objectId != null) {
            List<UUID> locked = jdbc.query("SELECT id FROM file_object WHERE id=? FOR UPDATE",
                    (row, index) -> row.getObject(1, UUID.class), objectId);
            if (locked.isEmpty()) { defer(job, "CHANGED_OWNER"); return true; }
            Boolean expired = jdbc.queryForObject("SELECT task_expires_at<=clock_timestamp() "
                    + "FROM file_object WHERE id=?", Boolean.class, objectId);
            if (Boolean.TRUE.equals(expired)) {
                Long complaints = jdbc.queryForObject("SELECT count(*) FROM complaint_attachment "
                        + "WHERE file_id=?", Long.class, objectId);
                if (complaints != null && complaints > 0) {
                    defer(job, "COMPLAINT_REFERENCE"); return true;
                }
                try { files.deleteFinal(job.key()); }
                catch (IOException ex) { throw new CleanupIoFailure(job.id(), ex); }
                // Commit a tombstone only after physical deletion succeeds. Retrying a
                // delete after a crash is safe and never renews the upload lifetime.
                jdbc.update("UPDATE file_object SET purged_at=clock_timestamp() "
                        + "WHERE id=? AND purged_at IS NULL", objectId);
                jdbc.update("DELETE FROM file_cleanup_job WHERE id=?", job.id());
                return true;
            }
            if (!owners.isEmpty()) { defer(job, "ACTIVE_OWNER"); return true; }
            if (hasAttachment(objectId)) { defer(job, "RETAINED_REFERENCE"); return true; }
            jdbc.update("DELETE FROM file_object WHERE id=?", objectId);
        } else if (!owners.isEmpty()) {
            defer(job, "ACTIVE_OWNER"); return true;
        }
        try { files.deleteFinal(job.key()); }
        catch (IOException ex) {
            // Roll back the metadata deletion; retry after the disk/operator issue clears.
            throw new CleanupIoFailure(job.id(), ex);
        }
        jdbc.update("DELETE FROM file_cleanup_job WHERE id=?", job.id());
        return true;
    }

    private boolean hasAttachment(UUID fileId) {
        Boolean attached = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM task_attachment "
                + "WHERE file_id=?) OR EXISTS (SELECT 1 FROM complaint_attachment WHERE file_id=?)",
                Boolean.class, fileId, fileId);
        return Boolean.TRUE.equals(attached);
    }

    private void queueExpiredTaskFiles() {
        mutations.admit();
        List<UUID> keys = jdbc.query("SELECT f.storage_key FROM file_object f "
                + "WHERE f.task_expires_at<=clock_timestamp() AND f.purged_at IS NULL "
                + "AND NOT EXISTS(SELECT 1 FROM complaint_attachment a WHERE a.file_id=f.id) "
                + "AND NOT EXISTS(SELECT 1 FROM file_cleanup_job j "
                + "WHERE j.storage_key=f.storage_key AND j.kind='FINAL') "
                + "ORDER BY f.task_expires_at,f.id LIMIT ? FOR UPDATE OF f SKIP LOCKED",
                (row, index) -> row.getObject(1, UUID.class), BATCH);
        for (UUID key : keys) enqueue("FINAL", key);
        // A previously queued removal must not postpone lifetime deletion by an hour.
        jdbc.update("UPDATE file_cleanup_job SET not_before=? WHERE id IN ("
                + "SELECT j.id FROM file_cleanup_job j JOIN file_object f "
                + "ON j.storage_key=f.storage_key WHERE j.kind='FINAL' "
                + "AND f.task_expires_at<=clock_timestamp() AND f.purged_at IS NULL "
                + "AND j.last_error IN ('ACTIVE_OWNER','RETAINED_REFERENCE','CHANGED_OWNER') "
                + "ORDER BY j.not_before,j.id LIMIT ? FOR UPDATE OF j SKIP LOCKED)",
                Timestamp.from(clock.instant()), BATCH);
    }

    private void enqueue(String kind, UUID key) {
        jdbc.update("INSERT INTO file_cleanup_job(id,storage_key,kind,not_before) "
                + "VALUES (?,?,?,?)", UUID.randomUUID(), key, kind,
                Timestamp.from(clock.instant()));
    }

    private void defer(Job job, String code) {
        jdbc.update("UPDATE file_cleanup_job SET not_before=?,last_error=? WHERE id=?",
                Timestamp.from(clock.instant().plus(1, ChronoUnit.HOURS)), code, job.id());
    }

    private void retry(Job job) {
        jdbc.update("UPDATE file_cleanup_job SET attempts=attempts+1,not_before=?,"
                + "last_error='FILESYSTEM' WHERE id=?",
                Timestamp.from(clock.instant().plus(1, ChronoUnit.MINUTES)), job.id());
    }

    private static final class CleanupIoFailure extends RuntimeException {
        private final UUID jobId;
        CleanupIoFailure(UUID jobId, IOException cause) { super(cause); this.jobId = jobId; }
    }
}

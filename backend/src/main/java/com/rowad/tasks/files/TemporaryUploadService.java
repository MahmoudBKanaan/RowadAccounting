package com.rowad.tasks.files;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.StorageCapacityService;
import com.rowad.operations.BusinessRuleException;
import com.rowad.operations.LocalWorkRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/** Owner-scoped disk staging. Verification and final attachment are separate commands. */
@Service
public class TemporaryUploadService {
    private static final long EXPIRY_HOURS = 24;
    private final AuthorizationPolicy authorization;
    private final BusinessMutationInterceptor mutations;
    private final LocalWorkRegistry work;
    private final StorageCapacityService capacity;
    private final FileValidationService validation;
    private final FileStore files;
    private final FileObjectRepository objects;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final Set<UUID> activeStaging = ConcurrentHashMap.newKeySet();

    public TemporaryUploadService(AuthorizationPolicy authorization,
            BusinessMutationInterceptor mutations, LocalWorkRegistry work,
            StorageCapacityService capacity,
            FileValidationService validation, FileStore files,
            FileObjectRepository objects, JdbcTemplate jdbc,
            TransactionTemplate transactions, Clock clock) {
        this.authorization = authorization;
        this.mutations = mutations;
        this.work = work;
        this.capacity = capacity;
        this.validation = validation;
        this.files = files;
        this.objects = objects;
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.clock = clock;
    }

    public record StagedUpload(UUID uploadId, String status, long byteSize, Instant expiresAt) {}
    public record VerifiedUpload(UUID uploadId, UUID fileId, String status, long byteSize,
            String sha256, String mimeClassification) {}

    public StagedUpload stage(MultipartFile file) {
        UUID actorId = creator();
        if (file == null) throw BusinessRuleException.invalidInput("UPLOAD_ONE_FILE",
                "يجب رفع ملف واحد فقط في كل طلب.");
        capacity.requireNewUpload();
        LocalWorkRegistry.Ticket ticket = work.tryEnter();
        if (ticket == null) throw maintenance();
        try (ticket) {
            UUID id = UUID.randomUUID();
            activeStaging.add(id);
            try {
                UUID token = UUID.randomUUID();
                UUID key = UUID.randomUUID();
                UUID finalKey = UUID.randomUUID();
                Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
                Instant expires = now.plus(EXPIRY_HOURS, ChronoUnit.HOURS);
                Path target = files.stagingPath(key);
                transactions.executeWithoutResult(status -> {
                    mutations.admit();
                    jdbc.update("INSERT INTO temporary_upload(id,token,uploader_id,storage_key,"
                            + "final_storage_key,state,created_at,expires_at) "
                            + "VALUES (?,?,?,?,?,'STAGING',?,?)",
                            id, token, actorId, key, finalKey, java.sql.Timestamp.from(now),
                            java.sql.Timestamp.from(expires));
                });
                try {
                    FileValidationService.ValidatedFile validated;
                    try (InputStream source = file.getInputStream()) {
                        validated = validation.validateAndCopy(source,
                                file.getOriginalFilename(), target);
                    }
                    transactions.executeWithoutResult(status -> {
                        mutations.admit();
                        int updated = jdbc.update("UPDATE temporary_upload SET state='STAGED',"
                                + "byte_size=?,original_name=?,mime_classification=?,sha256=? "
                                + "WHERE id=? AND uploader_id=? AND state='STAGING'",
                                validated.byteSize(), validated.displayName(),
                                validated.classification(), validated.sha256(), id, actorId);
                        if (updated != 1) throw BusinessRuleException.conflict("UPLOAD_CHANGED",
                                "تغيرت حالة الرفع. حدّث الصفحة وحاول مرة أخرى.");
                    });
                    return new StagedUpload(id, "STAGED", validated.byteSize(), expires);
                } catch (IOException | RuntimeException failure) {
                    try { Files.deleteIfExists(target); } catch (IOException ignored) { /* expiry cleanup */ }
                    transactions.executeWithoutResult(status -> jdbc.update(
                            "UPDATE temporary_upload SET state='FAILED' WHERE id=? AND state='STAGING'",
                            id));
                    if (failure instanceof IOException) throw BusinessRuleException.unavailable(
                            "UPLOAD_STORAGE_UNAVAILABLE", "تعذر حفظ الملف مؤقتاً. حاول مرة أخرى.");
                    throw (RuntimeException) failure;
                }
            } finally { activeStaging.remove(id); }
        }
    }

    /** Process-local guard for a long-running STAGING stream outside its insert transaction. */
    boolean isStagingActive(UUID id) { return activeStaging.contains(id); }

    /** Internal task-save preparation; Appendix C has no public finalize route. */
    public VerifiedUpload finalize(UUID id) {
        UUID actorId = creator();
        LocalWorkRegistry.Ticket ticket = work.tryEnter();
        if (ticket == null) throw maintenance();
        try (ticket) {
            return transactions.execute(status -> {
                mutations.admit();
                List<FinalizationRow> rows = jdbc.query("SELECT storage_key,final_storage_key,"
                        + "original_name,byte_size,mime_classification,sha256,state,"
                        + "expires_at,file_id,created_at FROM temporary_upload "
                        + "WHERE id=? AND uploader_id=? FOR UPDATE",
                        (rs, index) -> new FinalizationRow(rs.getObject(1, UUID.class),
                                rs.getObject(2, UUID.class), rs.getString(3),
                                rs.getObject(4, Long.class), rs.getString(5), rs.getString(6),
                                rs.getString(7), rs.getTimestamp(8).toInstant(),
                                rs.getObject(9, UUID.class), rs.getTimestamp(10).toInstant()), id, actorId);
                if (rows.isEmpty()) throw BusinessRuleException.notFound("UPLOAD_NOT_FOUND",
                        "لم يتم العثور على الرفع المؤقت.");
                FinalizationRow row = rows.getFirst();
                if ("VERIFIED".equals(row.state())) {
                    FileObjectRepository.FileObject saved = objects.find(row.fileId(), actorId);
                    if (saved == null || !saved.storageKey().equals(row.finalKey())) {
                        throw BusinessRuleException.conflict("UPLOAD_REFERENCE_INVALID",
                                "مرجع الملف غير مكتمل. اتصل بالمسؤول.");
                    }
                    files.verifyFinal(saved.blob());
                    return verified(id, saved.id(), saved.blob());
                }
                if (!"STAGED".equals(row.state()) || row.byteSize() == null
                        || row.originalName() == null || row.mimeClassification() == null
                        || row.sha256() == null || row.finalKey() == null) {
                    throw BusinessRuleException.conflict("UPLOAD_NOT_STAGED",
                            "الملف غير جاهز للتحقق النهائي. أعد رفعه.");
                }
                if (!row.expiresAt().isAfter(clock.instant())) {
                    throw BusinessRuleException.conflict("UPLOAD_EXPIRED",
                            "انتهت صلاحية الرفع المؤقت. أعد رفع الملف.");
                }
                FileStore.Blob blob = files.finalizeStaged(row.stagingKey(), row.finalKey(),
                        row.originalName(), row.byteSize(), row.mimeClassification(), row.sha256());
                UUID fileId = UUID.randomUUID();
                objects.insert(fileId, blob, actorId,
                        clock.instant().truncatedTo(ChronoUnit.MICROS), row.uploadedAt());
                int updated = jdbc.update("UPDATE temporary_upload SET state='VERIFIED',file_id=? "
                        + "WHERE id=? AND uploader_id=? AND state='STAGED'", fileId, id, actorId);
                if (updated != 1) throw BusinessRuleException.conflict("UPLOAD_CHANGED",
                        "تغيرت حالة الرفع. حدّث الصفحة وحاول مرة أخرى.");
                return verified(id, fileId, blob);
            });
        }
    }

    private static VerifiedUpload verified(UUID uploadId, UUID fileId, FileStore.Blob blob) {
        return new VerifiedUpload(uploadId, fileId, "VERIFIED", blob.byteSize(),
                blob.sha256(), blob.mimeClassification());
    }

    public void cancel(UUID id) {
        UUID actorId = creator();
        LocalWorkRegistry.Ticket ticket = work.tryEnter();
        if (ticket == null) throw maintenance();
        try (ticket) {
            transactions.executeWithoutResult(status -> {
                mutations.admit();
                List<UploadRow> rows = jdbc.query("SELECT storage_key,state FROM temporary_upload "
                        + "WHERE id=? AND uploader_id=? FOR UPDATE",
                        (rs, index) -> new UploadRow(rs.getObject(1, UUID.class), rs.getString(2)),
                        id, actorId);
                if (rows.isEmpty()) throw BusinessRuleException.notFound("UPLOAD_NOT_FOUND",
                        "لم يتم العثور على الرفع المؤقت.");
                UploadRow row = rows.getFirst();
                if (!"STAGED".equals(row.state()) && !"FAILED".equals(row.state())) {
                    throw BusinessRuleException.conflict("UPLOAD_NOT_CANCELLABLE",
                            "لا يمكن حذف ملف قيد الرفع أو مرتبط بمهمة.");
                }
                try {
                    Files.deleteIfExists(files.stagingPath(row.key()));
                } catch (IOException ex) {
                    throw BusinessRuleException.unavailable("UPLOAD_STORAGE_UNAVAILABLE",
                            "تعذر حذف الملف المؤقت. حاول مرة أخرى.");
                }
                jdbc.update("DELETE FROM temporary_upload WHERE id=? AND uploader_id=?", id, actorId);
            });
        }
    }

    private UUID creator() {
        // Staging also serves complaints, which every signed-in user may submit.
        // The parent task or complaint command authorizes the final binding.
        return authorization.currentActor().id();
    }

    private static BusinessRuleException maintenance() {
        return BusinessRuleException.unavailable("LOCAL_MAINTENANCE",
                "النظام في وضع الصيانة مؤقتاً. حاول مرة أخرى بعد اكتمال النسخ الاحتياطي.");
    }

    private record UploadRow(UUID key, String state) {}
    private record FinalizationRow(UUID stagingKey, UUID finalKey, String originalName,
            Long byteSize, String mimeClassification, String sha256, String state,
            Instant expiresAt, UUID fileId, Instant uploadedAt) {}
}

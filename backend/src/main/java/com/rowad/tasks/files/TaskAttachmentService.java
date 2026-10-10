package com.rowad.tasks.files;

import com.rowad.operations.BusinessRuleException;
import com.rowad.tasks.AttachmentKind;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Binds only completed, owner-scoped uploads within a locked task command transaction. */
@Service
public class TaskAttachmentService {
    public record Selection(UUID uploadId, UUID retainedFileId, AttachmentKind kind,
            int position, UUID orderLineId) {
        public Selection(UUID uploadId, UUID retainedFileId, AttachmentKind kind, int position) {
            this(uploadId, retainedFileId, kind, position, null);
        }
        public Selection {
            if ((uploadId == null) == (retainedFileId == null)) {
                throw invalid("حدد ملفاً جديداً أو ملفاً مرتبطاً واحداً لكل مرفق.");
            }
        }
    }

    private record Existing(UUID fileId, java.sql.Timestamp attachedAt) {}
    private record Upload(UUID fileId, String state, java.time.Instant expiresAt) {}
    private record Binding(UUID fileId, AttachmentKind kind, int position,
            java.sql.Timestamp attachedAt, UUID uploadId, UUID orderLineId) {}

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final FileObjectRepository objects;
    private final FileStore files;
    private final FileCleanupWorker cleanup;

    public TaskAttachmentService(JdbcTemplate jdbc, Clock clock,
            FileObjectRepository objects, FileStore files, FileCleanupWorker cleanup) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.objects = objects;
        this.files = files;
        this.cleanup = cleanup;
    }

    /** Caller must hold the parent row lock (or have just inserted the parent). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void replace(UUID taskId, UUID actorId, List<Selection> requested) {
        validateSelections(requested);
        if (taskId == null || actorId == null) throw invalid("مرجع المهمة أو صاحبها غير صالح.");
        Map<UUID, Existing> existing = new HashMap<>();
        for (Existing saved : jdbc.query(
                "SELECT file_id,attached_at FROM task_attachment WHERE task_id=?",
                (rs, index) -> new Existing(rs.getObject(1, UUID.class),
                        rs.getTimestamp(2)), taskId)) {
            existing.put(saved.fileId(), saved);
        }
        List<Binding> bindings = new ArrayList<>(requested.size());
        for (Selection choice : requested) {
            if (choice.retainedFileId() != null) {
                Existing saved = existing.get(choice.retainedFileId());
                if (saved == null) throw BusinessRuleException.conflict("ATTACHMENT_NOT_RETAINED",
                        "الملف المحدد ليس مرتبطاً بهذه المهمة. حدّث الصفحة.");
                Boolean available = jdbc.queryForObject("SELECT purged_at IS NULL "
                        + "AND task_expires_at > clock_timestamp() FROM file_object WHERE id=?",
                        Boolean.class, saved.fileId());
                if (!Boolean.TRUE.equals(available)) throw BusinessRuleException.conflict(
                        "TASK_FILE_EXPIRED", "انتهت صلاحية المرفق بعد ٢٥ يوماً. أزل الملف وأرفق نسخة جديدة.");
                bindings.add(new Binding(saved.fileId(), choice.kind(), choice.position(),
                        saved.attachedAt(), null, choice.orderLineId()));
                continue;
            }
            List<Upload> found = jdbc.query("SELECT t.file_id,t.state,t.expires_at "
                    + "FROM temporary_upload t JOIN file_object f "
                    + "ON f.id=t.file_id AND f.uploader_id=t.uploader_id "
                    + "WHERE t.id=? AND t.uploader_id=? FOR UPDATE OF t",
                    (rs, index) -> new Upload(rs.getObject(1, UUID.class), rs.getString(2),
                            rs.getTimestamp(3).toInstant()), choice.uploadId(), actorId);
            if (found.isEmpty()) throw BusinessRuleException.notFound("UPLOAD_NOT_FOUND",
                    "لم يتم العثور على رفع مكتمل يخصك.");
            Upload upload = found.getFirst();
            if (!"VERIFIED".equals(upload.state()) || upload.fileId() == null) {
                throw BusinessRuleException.conflict("UPLOAD_NOT_VERIFIED",
                        "الملف لم يكتمل التحقق منه أو سبق استخدامه.");
            }
            if (!upload.expiresAt().isAfter(clock.instant())) {
                throw BusinessRuleException.conflict("UPLOAD_EXPIRED",
                        "انتهت صلاحية الرفع المؤقت. أعد رفع الملف.");
            }
            Long priorBindings = jdbc.queryForObject(
                    "SELECT count(*) FROM task_attachment WHERE file_id=?", Long.class,
                    upload.fileId());
            if (priorBindings != null && priorBindings > 0) {
                throw BusinessRuleException.conflict("UPLOAD_ALREADY_BOUND",
                        "هذا الملف مرتبط بمهمة أخرى ولا يمكن استخدامه مرة ثانية.");
            }
            FileObjectRepository.FileObject object = objects.find(upload.fileId(), actorId);
            if (object == null) throw BusinessRuleException.conflict("UPLOAD_REFERENCE_INVALID",
                    "مرجع الملف غير مكتمل. أعد رفع الملف.");
            files.verifyFinal(object.blob());
            bindings.add(new Binding(upload.fileId(), choice.kind(), choice.position(),
                    java.sql.Timestamp.from(clock.instant()), choice.uploadId(),
                    choice.orderLineId()));
        }
        Set<UUID> files = new HashSet<>();
        for (Binding binding : bindings) {
            if (!files.add(binding.fileId())) throw invalid("لا يمكن ربط الملف نفسه مرتين.");
        }

        // Reinsert as one transaction so position swaps are legal; retain provenance timestamps.
        jdbc.update("DELETE FROM task_attachment WHERE task_id=?", taskId);
        for (Binding binding : bindings) {
            jdbc.update("INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position,attached_at,order_line_id) "
                    + "VALUES (?,?,?,?,?,?,?)", taskId, binding.fileId(), actorId,
                    binding.kind().name(), binding.position(), binding.attachedAt(),
                    binding.orderLineId());
            if (binding.uploadId() != null) {
                int consumed = jdbc.update("UPDATE temporary_upload SET state='CONSUMED' "
                        + "WHERE id=? AND uploader_id=? AND state='VERIFIED'",
                        binding.uploadId(), actorId);
                if (consumed != 1) throw BusinessRuleException.conflict("UPLOAD_CHANGED",
                        "تغيرت حالة الرفع. حدّث الصفحة وحاول مرة أخرى.");
            }
        }

        Set<UUID> removed = new HashSet<>(existing.keySet());
        removed.removeAll(files);
        cleanup.queueRemovedFiles(removed);
    }

    /** Pure shape validation before a task command finalizes any staged file. */
    public static void validateSelections(List<Selection> requested) {
        if (requested == null || requested.isEmpty()
                || requested.size() > 10) {
            throw invalid("تحتاج المهمة إلى ملف تصميم واحد على الأقل وبحد أقصى عشرة مرفقات.");
        }
        Set<Integer> positions = new HashSet<>();
        Set<UUID> uploadIds = new HashSet<>();
        Set<UUID> retainedIds = new HashSet<>();
        boolean design = false;
        for (Selection choice : requested) {
            if (choice == null || choice.kind() == null || choice.position() < 1
                    || choice.position() > 10 || !positions.add(choice.position())) {
                throw invalid("نوع المرفق أو ترتيبه غير صالح أو مكرر.");
            }
            design |= choice.kind() == AttachmentKind.DESIGN;
            if (choice.uploadId() != null && !uploadIds.add(choice.uploadId())) {
                throw invalid("لا يمكن ربط الرفع نفسه مرتين.");
            }
            if (choice.retainedFileId() != null && !retainedIds.add(choice.retainedFileId())) {
                throw invalid("لا يمكن ربط الملف نفسه مرتين.");
            }
        }
        if (!design) throw invalid("يجب إرفاق ملف تصميم واحد على الأقل.");
    }

    private static BusinessRuleException invalid(String message) {
        return BusinessRuleException.invalidInput("TASK_ATTACHMENTS_INVALID", message);
    }
}

package com.rowad.complaints;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.api.ApiPage;
import com.rowad.shared.validation.SafeText;
import com.rowad.tasks.files.FileObjectRepository;
import com.rowad.tasks.files.FileStore;
import com.rowad.tasks.files.TemporaryUploadService;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ComplaintService {
    public enum Type {
        ORDER_SERVICE("الطلبات وخدمة العملاء"),
        PRINT_QUALITY("جودة الطباعة أو المنتج"),
        DESIGN("التصميم والمواصفات"),
        DELAY("تأخر التنفيذ"),
        BILLING("الفواتير والأسعار"),
        PAYMENT("السداد والاسترداد"),
        DELIVERY_INSTALLATION("التسليم والتركيب"),
        STAFF_CONDUCT("سلوك الموظفين"),
        SYSTEM("النظام أو الملفات"),
        OTHER("أخرى");
        private final String labelAr;
        Type(String labelAr) { this.labelAr = labelAr; }
        public String getCode() { return name(); }
        public String getLabelAr() { return labelAr; }
    }

    public record CreateRequest(boolean anonymous, String typeCode, String title,
            String body, List<UUID> uploadIds) {}
    public record TypeView(String code, String labelAr) {}
    public record Created(UUID id, Instant createdAt) {}
    public record Summary(UUID id, String typeCode, String title, boolean anonymous,
            String creatorName, Instant createdAt, int attachmentCount,
            String status, String decisionReply, Instant decidedAt, long version) {}
    public record Attachment(UUID id, String name, long byteSize) {}
    public record Detail(Summary complaint, String body, List<Attachment> attachments) {}
    public record Filters(String status, String typeCode, String search, Boolean anonymous,
            String from, String to) {}
    public record Decision(String status, String reply, long version) {}
    private static final ZoneId RIYADH = ZoneId.of("Asia/Riyadh");

    private final AuthorizationPolicy authorization;
    private final BusinessMutationInterceptor mutations;
    private final TemporaryUploadService uploads;
    private final FileObjectRepository objects;
    private final FileStore files;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public ComplaintService(AuthorizationPolicy authorization, BusinessMutationInterceptor mutations,
            TemporaryUploadService uploads, FileObjectRepository objects, FileStore files,
            JdbcTemplate jdbc, TransactionTemplate transactions, Clock clock) {
        this.authorization = authorization;
        this.mutations = mutations;
        this.uploads = uploads;
        this.objects = objects;
        this.files = files;
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.clock = clock;
    }

    public Created create(CreateRequest request) {
        UUID actorId = authorization.currentActor().id();
        if (request == null || request.typeCode() == null || request.title() == null
                || request.body() == null || request.uploadIds() == null) throw invalid();
        try { Type.valueOf(request.typeCode()); }
        catch (IllegalArgumentException ex) { throw invalid(); }
        String title = request.title().trim();
        String body = request.body().trim();
        if (title.isEmpty() || title.length() > 200 || body.isEmpty() || body.length() > 5000
                || !SafeText.isSafe(title) || !SafeText.isSafe(body)
                || request.uploadIds().size() > 10
                || request.uploadIds().stream().anyMatch(id -> id == null)
                || new HashSet<>(request.uploadIds()).size() != request.uploadIds().size()) {
            throw invalid();
        }
        // Finalization verifies each blob before the complaint can reference it.
        for (UUID uploadId : request.uploadIds()) uploads.finalize(uploadId);
        return transactions.execute(status -> {
            if (!actorId.equals(authorization.currentActor().id()))
                throw BusinessRuleException.conflict("COMPLAINT_SESSION_CHANGED",
                        "تغيرت الجلسة أثناء إرسال الشكوى. سجّل الدخول من جديد.");
            mutations.admit();
            UUID complaintId = UUID.randomUUID();
            Instant createdAt = clock.instant();
            jdbc.update("INSERT INTO complaint(id,submitted_by,anonymous,type_code,title,body,created_at) "
                    + "VALUES (?,?,?,?,?,?,?)", complaintId, actorId, request.anonymous(),
                    request.typeCode(), title, body, Timestamp.from(createdAt));
            for (int index = 0; index < request.uploadIds().size(); index++) {
                UUID uploadId = request.uploadIds().get(index);
                List<UUID> ids = jdbc.query("SELECT file_id FROM temporary_upload "
                        + "WHERE id=? AND uploader_id=? AND state='VERIFIED' AND expires_at>? "
                        + "FOR UPDATE", (row, number) -> row.getObject(1, UUID.class),
                        uploadId, actorId, Timestamp.from(clock.instant()));
                if (ids.isEmpty()) throw BusinessRuleException.conflict("COMPLAINT_UPLOAD_INVALID",
                        "أحد الملفات لم يكتمل أو استُخدم بالفعل. أعد رفعه.");
                UUID fileId = ids.getFirst();
                FileObjectRepository.FileObject file = objects.find(fileId, actorId);
                if (file == null) throw BusinessRuleException.conflict("COMPLAINT_UPLOAD_INVALID",
                        "تعذر التحقق من الملف المرفق. أعد رفعه.");
                files.verifyFinal(new FileStore.Blob(file.storageKey(), file.originalName(),
                        file.byteSize(), file.mimeClassification(), file.sha256()));
                jdbc.update("INSERT INTO complaint_attachment(complaint_id,file_id,submitted_by,position) "
                        + "VALUES (?,?,?,?)", complaintId, fileId, actorId, index + 1);
                if (jdbc.update("UPDATE temporary_upload SET state='CONSUMED' "
                        + "WHERE id=? AND uploader_id=? AND state='VERIFIED'", uploadId, actorId) != 1) {
                    throw BusinessRuleException.conflict("COMPLAINT_UPLOAD_INVALID",
                            "تغيرت حالة أحد الملفات. أعد المحاولة.");
                }
            }
            return new Created(complaintId, createdAt);
        });
    }

    public ApiPage<Summary> list(int page, int size) {
        return list(page, size, new Filters("PENDING", null, null, null, null, null));
    }

    public ApiPage<Summary> list(int page, int size, Filters filters) {
        manager();
        return search(page, size, filters, null);
    }

    public ApiPage<Summary> mine(int page, int size, Filters filters) {
        return search(page, size, filters, authorization.currentActor().id());
    }

    private ApiPage<Summary> search(int page, int size, Filters filters, UUID owner) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE)
            throw BusinessRuleException.invalidInput("COMPLAINT_PAGE_INVALID",
                    "رقم الصفحة أو حجمها غير صالح.");
        Filters selected = filters == null ? new Filters(null, null, null, null, null, null) : filters;
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (owner != null) { where.append(" AND c.submitted_by=?"); args.add(owner); }
        if (selected.status() != null && !selected.status().isBlank()
                && !"ALL".equals(selected.status())) {
            if (!List.of("PENDING", "ACCEPTED", "REJECTED").contains(selected.status()))
                throw invalidFilter();
            where.append(" AND c.status=?"); args.add(selected.status());
        }
        if (selected.typeCode() != null && !selected.typeCode().isBlank()) {
            try { Type.valueOf(selected.typeCode()); }
            catch (IllegalArgumentException ex) { throw invalidFilter(); }
            where.append(" AND c.type_code=?"); args.add(selected.typeCode());
        }
        if (selected.anonymous() != null) {
            where.append(" AND c.anonymous=?"); args.add(selected.anonymous());
        }
        if (selected.search() != null && !selected.search().isBlank()) {
            String term = selected.search().trim();
            if (term.length() > 100 || !SafeText.isSafe(term)) throw invalidFilter();
            where.append(" AND (c.title ILIKE ? ESCAPE '\\' OR c.body ILIKE ? ESCAPE '\\')");
            String pattern = "%" + term.replace("\\", "\\\\")
                    .replace("%", "\\%").replace("_", "\\_") + "%";
            args.add(pattern); args.add(pattern);
        }
        try {
            LocalDate from = selected.from() == null || selected.from().isBlank()
                    ? null : LocalDate.parse(selected.from());
            LocalDate to = selected.to() == null || selected.to().isBlank()
                    ? null : LocalDate.parse(selected.to());
            if (from != null && to != null && from.isAfter(to)) throw invalidFilter();
            if (from != null) { where.append(" AND c.created_at>=?");
                args.add(Timestamp.from(from.atStartOfDay(RIYADH).toInstant())); }
            if (to != null) { where.append(" AND c.created_at<?");
                args.add(Timestamp.from(to.plusDays(1).atStartOfDay(RIYADH).toInstant())); }
        } catch (DateTimeException ex) { throw invalidFilter(); }
        long total = jdbc.queryForObject("SELECT count(*) FROM complaint c" + where,
                Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size); pageArgs.add((long) page * size);
        List<Summary> rows = jdbc.query("SELECT c.id,c.type_code,c.title,c.anonymous,"
                + "CASE WHEN c.anonymous THEN NULL ELSE u.display_name END,c.created_at,"
                + "(SELECT count(*) FROM complaint_attachment a WHERE a.complaint_id=c.id),"
                + "c.status,c.decision_reply,c.decided_at,c.version "
                + "FROM complaint c JOIN app_user u ON u.id=c.submitted_by "
                + where + " ORDER BY c.created_at DESC,c.id DESC LIMIT ? OFFSET ?",
                (row, index) -> summary(row), pageArgs.toArray());
        return new ApiPage<>(rows, page, size, total);
    }

    public Detail detail(UUID id) {
        var actor = authorization.currentActor();
        List<Detail> found = jdbc.query("SELECT c.id,c.type_code,c.title,c.anonymous,"
                + "CASE WHEN c.anonymous THEN NULL ELSE u.display_name END,c.created_at,"
                + "(SELECT count(*) FROM complaint_attachment a WHERE a.complaint_id=c.id),"
                + "c.status,c.decision_reply,c.decided_at,c.version,c.body,c.submitted_by "
                + "FROM complaint c JOIN app_user u ON u.id=c.submitted_by WHERE c.id=?",
                (row, index) -> {
                    if (!actor.id().equals(row.getObject(13, UUID.class))
                            && !isManager(actor)) throw new AccessDeniedException(
                                    "ليست لديك صلاحية لعرض هذه الشكوى.");
                    return new Detail(summary(row), row.getString(12), List.of());
                }, id);
        if (found.isEmpty()) throw BusinessRuleException.notFound("COMPLAINT_NOT_FOUND",
                "الشكوى غير موجودة.");
        List<Attachment> attached = jdbc.query("SELECT f.id,f.original_name,f.byte_size "
                + "FROM complaint_attachment a JOIN file_object f ON f.id=a.file_id "
                + "WHERE a.complaint_id=? ORDER BY a.position",
                (row, index) -> new Attachment(row.getObject(1, UUID.class),
                        row.getString(2), row.getLong(3)), id);
        Detail base = found.getFirst();
        Summary summary = base.complaint();
        return new Detail(new Summary(summary.id(), summary.typeCode(), summary.title(),
                summary.anonymous(), summary.creatorName(), summary.createdAt(), attached.size(),
                summary.status(), summary.decisionReply(), summary.decidedAt(), summary.version()),
                base.body(), attached);
    }

    public FileStore.Blob download(UUID complaintId, UUID fileId) {
        var actor = authorization.currentActor();
        List<FileStore.Blob> found = jdbc.query("SELECT f.storage_key,f.original_name,"
                + "f.byte_size,f.mime_classification,f.sha256 FROM complaint_attachment a "
                + "JOIN file_object f ON f.id=a.file_id JOIN complaint c ON c.id=a.complaint_id "
                + "WHERE a.complaint_id=? AND a.file_id=? AND (c.submitted_by=? OR ?)",
                (row, index) -> new FileStore.Blob(row.getObject(1, UUID.class),
                        row.getString(2), row.getLong(3), row.getString(4), row.getString(5)),
                complaintId, fileId, actor.id(), isManager(actor));
        if (found.isEmpty()) throw BusinessRuleException.notFound("COMPLAINT_FILE_NOT_FOUND",
                "الملف غير موجود.");
        return found.getFirst();
    }

    public Detail decide(UUID id, Decision decision) {
        var actor = authorization.currentActor();
        authorization.requireProtectedManagerGrant(actor, "complaints.read");
        if (decision == null || decision.status() == null
                || !List.of("ACCEPTED", "REJECTED").contains(decision.status())
                || decision.reply() == null || decision.reply().trim().isEmpty()
                || decision.reply().trim().length() > 2000 || !SafeText.isSafe(decision.reply().trim())
                || decision.version() < 0) throw BusinessRuleException.invalidInput(
                        "COMPLAINT_DECISION_INVALID", "اختر قبول الشكوى أو رفضها واكتب رداً واضحاً.");
        transactions.executeWithoutResult(status -> {
            mutations.admit();
            int updated = jdbc.update("UPDATE complaint SET status=?,decision_reply=?,decided_by=?,"
                    + "decided_at=?,version=version+1 WHERE id=? AND status='PENDING' AND version=?",
                    decision.status(), decision.reply().trim(), actor.id(),
                    Timestamp.from(clock.instant()), id, decision.version());
            if (updated != 1) throw BusinessRuleException.conflict("COMPLAINT_ALREADY_DECIDED",
                    "تغيرت حالة الشكوى أو تمت معالجتها. حدّث التفاصيل.");
        });
        return detail(id);
    }

    private static Summary summary(java.sql.ResultSet row) throws java.sql.SQLException {
        Timestamp decided = row.getTimestamp(10);
        return new Summary(row.getObject(1, UUID.class), row.getString(2), row.getString(3),
                row.getBoolean(4), row.getString(5), row.getTimestamp(6).toInstant(),
                row.getInt(7), row.getString(8), row.getString(9),
                decided == null ? null : decided.toInstant(), row.getLong(11));
    }

    private boolean isManager(AuthorizationPolicy.Actor actor) {
        return actor.protectedManager() && actor.has("complaints.read");
    }

    private void manager() {
        authorization.requireProtectedManagerGrant(authorization.currentActor(), "complaints.read");
    }

    private static BusinessRuleException invalid() {
        return BusinessRuleException.invalidInput("COMPLAINT_INVALID",
                "تحقق من نوع الشكوى وعنوانها ونصها وملفاتها (بحد أقصى عشرة ملفات).");
    }

    private static BusinessRuleException invalidFilter() {
        return BusinessRuleException.invalidInput("COMPLAINT_FILTER_INVALID",
                "عوامل تصفية الشكاوى غير صالحة.");
    }
}

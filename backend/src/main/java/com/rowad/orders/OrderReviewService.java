package com.rowad.orders;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.notifications.DomainEventWriter;
import com.rowad.notifications.EventEnvelope;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.api.ApiPage;
import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.validation.SafeText;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Review changes only the manager decision, never order pricing or financial state. */
@Service
public class OrderReviewService {
    public record Summary(UUID id, OrderNumber number, String customerName,
            String creatorName, String financialStatus, boolean invoiceIssued,
            MoneyAmount grossTotal, String reviewStatus, String reviewNote,
            String reviewerName, Instant reviewedAt, Instant createdAt,
            Instant updatedAt, long version, long reviewVersion, int manualLineCount) {}
    public record ManualLine(int position, String nameAr, String unit,
            MoneyAmount catalogUnitGross, MoneyAmount appliedUnitGross,
            BigDecimal quantity, String selectedOptionLabels, String note) {}
    public record History(String action, String actorName, String note,
            long orderVersion, Instant createdAt) {}
    public record Detail(Summary order, List<ManualLine> manualLines,
            List<History> history) {}
    public record Decision(String action, String note) {}
    private record Locked(UUID createdBy, boolean flagged, String status,
            long version, long reviewVersion) {}

    private final AuthorizationPolicy authorization;
    private final BusinessMutationInterceptor mutations;
    private final DomainEventWriter events;
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;

    public OrderReviewService(AuthorizationPolicy authorization,
            BusinessMutationInterceptor mutations, DomainEventWriter events,
            JdbcTemplate jdbc, NamedParameterJdbcTemplate named) {
        this.authorization = authorization;
        this.mutations = mutations;
        this.events = events;
        this.jdbc = jdbc;
        this.named = named;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ApiPage<Summary> list(String state, int page, int size) {
        requireReviewer();
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE)
            throw BusinessRuleException.invalidInput("REVIEW_PAGE_INVALID",
                    "رقم الصفحة أو حجمها خارج النطاق المسموح.");
        String condition = switch (state) {
            case "OPEN" -> " AND o.review_status IN ('PENDING','INVESTIGATING')";
            case "PENDING", "INVESTIGATING", "ACCEPTED" -> " AND o.review_status=:state";
            case "ALL" -> "";
            default -> throw BusinessRuleException.invalidInput("REVIEW_STATE_INVALID",
                    "حالة المراجعة المطلوبة غير صالحة.");
        };
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("state", state).addValue("limit", size)
                .addValue("offset", (long) page * size);
        String where = " WHERE o.manual_review_required" + condition;
        Long total = named.queryForObject("SELECT count(*) FROM sales_order o" + where,
                params, Long.class);
        List<Summary> items = named.query(summarySql() + where
                + " ORDER BY CASE o.review_status WHEN 'INVESTIGATING' THEN 0 "
                + "WHEN 'PENDING' THEN 1 ELSE 2 END,o.updated_at DESC,o.id DESC "
                + "LIMIT :limit OFFSET :offset", params, (row, index) -> summary(row));
        return new ApiPage<>(items, page, size, total == null ? 0 : total);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Detail detail(UUID id) {
        requireReviewer();
        List<Summary> found = named.query(summarySql()
                + " WHERE o.id=:id AND o.manual_review_required",
                new MapSqlParameterSource("id", id), (row, index) -> summary(row));
        if (found.isEmpty()) throw BusinessRuleException.notFound("REVIEW_ORDER_NOT_FOUND",
                "لم يعد هذا الطلب بحاجة إلى مراجعة سعر يدوي.");
        List<ManualLine> lines = jdbc.query("SELECT position,name_snapshot,unit_snapshot,"
                + "catalog_price_gross_snapshot,applied_unit_price_gross,quantity,"
                + "selected_option_labels,note FROM order_line WHERE order_id=? "
                + "AND (manual_price_used OR EXISTS (SELECT 1 FROM sales_order o "
                + "WHERE o.id=order_id AND o.pricing_mode='MANUAL')) ORDER BY position",
                (row, index) -> new ManualLine(
                row.getInt(1), row.getString(2), row.getString(3),
                new MoneyAmount(row.getBigDecimal(4)), new MoneyAmount(row.getBigDecimal(5)),
                row.getBigDecimal(6), row.getString(7), row.getString(8)), id);
        List<History> history = jdbc.query("SELECT e.action,u.display_name,e.note,"
                + "e.order_version,e.created_at FROM order_review_event e "
                + "JOIN app_user u ON u.id=e.actor_id WHERE e.order_id=? "
                + "ORDER BY e.created_at DESC,e.id DESC", (row, index) -> new History(
                row.getString(1), row.getString(2), row.getString(3), row.getLong(4),
                row.getTimestamp(5).toInstant()), id);
        return new Detail(found.getFirst(), lines, history);
    }

    @Transactional
    public Detail decide(UUID id, long expectedReviewVersion, Decision decision) {
        var actor = authorization.currentActor();
        authorization.requireProtectedManagerGrant(actor, "orders.review");
        mutations.admit();
        if (decision == null || !List.of("ACCEPT", "INVESTIGATE").contains(decision.action()))
            throw BusinessRuleException.invalidInput("REVIEW_ACTION_INVALID",
                    "اختر قبول السعر أو طلب مزيد من التحقيق.");
        String note = decision.note() == null ? null : decision.note().strip();
        if (note != null && note.isEmpty()) note = null;
        if (note != null && (note.codePointCount(0, note.length()) > 2000
                || !SafeText.isSafe(note)))
            throw BusinessRuleException.invalidInput("REVIEW_NOTE_INVALID",
                    "ملاحظة المراجعة طويلة أو تحتوي على محارف غير مسموحة.");
        if ("INVESTIGATE".equals(decision.action()) && note == null)
            throw BusinessRuleException.invalidInput("REVIEW_NOTE_REQUIRED",
                    "اكتب سبب إحالة الطلب لمزيد من التحقيق.");
        List<Locked> found = jdbc.query("SELECT created_by,manual_review_required,"
                + "review_status,version,review_version FROM sales_order WHERE id=? FOR UPDATE",
                (row, index) -> new Locked(row.getObject(1, UUID.class), row.getBoolean(2),
                        row.getString(3), row.getLong(4), row.getLong(5)), id);
        if (found.isEmpty()) throw BusinessRuleException.notFound("REVIEW_ORDER_NOT_FOUND",
                "لم يتم العثور على الطلب.");
        Locked order = found.getFirst();
        if (!order.flagged()) throw BusinessRuleException.conflict("REVIEW_NOT_REQUIRED",
                "لم يعد هذا الطلب يحتوي على سعر يدوي يحتاج مراجعة.");
        if (order.reviewVersion() != expectedReviewVersion)
            throw BusinessRuleException.conflict("REVIEW_ORDER_CHANGED",
                    "تغير الطلب أو قرار مراجع آخر. حدّث التفاصيل قبل اتخاذ القرار.");
        if ("ACCEPT".equals(decision.action()) && "ACCEPTED".equals(order.status()))
            throw BusinessRuleException.conflict("REVIEW_ALREADY_ACCEPTED",
                    "قُبل هذا الطلب بالفعل. حدّث التفاصيل.");
        String status = "ACCEPT".equals(decision.action()) ? "ACCEPTED" : "INVESTIGATING";
        int changed = jdbc.update("UPDATE sales_order SET review_status=?,review_note=?,"
                + "reviewed_by=?,reviewed_at=CURRENT_TIMESTAMP,"
                + "updated_at=CURRENT_TIMESTAMP,version=version+1,"
                + "review_version=review_version+1 WHERE id=? AND review_version=?",
                status, note, actor.id(), id, expectedReviewVersion);
        if (changed != 1) throw BusinessRuleException.conflict("REVIEW_ORDER_CHANGED",
                "تغير الطلب. حدّث التفاصيل قبل اتخاذ القرار.");
        jdbc.update("INSERT INTO order_review_event "
                + "(id,order_id,actor_id,action,note,order_version) VALUES (?,?,?,?,?,?)",
                UUID.randomUUID(), id, actor.id(), decision.action(), note,
                order.version() + 1);
        events.write(DomainEventWriter.Type.ORDER_UPDATED, id, order.version() + 1,
                order.createdBy(), EventEnvelope.RecipientScope.OWNER, null, null);
        return detail(id);
    }

    private void requireReviewer() {
        authorization.requireProtectedManagerGrant(authorization.currentActor(), "orders.review");
    }

    private static String summarySql() {
        return "SELECT o.id,o.number_value,o.customer_name,creator.display_name AS creator_name,"
                + "o.status,o.invoice_id,o.gross_total,o.review_status,o.review_note,"
                + "reviewer.display_name AS reviewer_name,o.reviewed_at,o.created_at,o.updated_at,"
                + "o.version,o.review_version,(SELECT count(*) FROM order_line l WHERE l.order_id=o.id "
                + "AND (l.manual_price_used OR o.pricing_mode='MANUAL')) "
                + "AS manual_line_count FROM sales_order o "
                + "JOIN app_user creator ON creator.id=o.created_by "
                + "LEFT JOIN app_user reviewer ON reviewer.id=o.reviewed_by";
    }

    private static Summary summary(java.sql.ResultSet row) throws java.sql.SQLException {
        return new Summary(row.getObject("id", UUID.class),
                new OrderNumber(row.getLong("number_value")),
                row.getString("customer_name"), row.getString("creator_name"),
                row.getString("status"), row.getObject("invoice_id") != null,
                new MoneyAmount(row.getBigDecimal("gross_total")),
                row.getString("review_status"), row.getString("review_note"),
                row.getString("reviewer_name"),
                row.getTimestamp("reviewed_at") == null ? null
                        : row.getTimestamp("reviewed_at").toInstant(),
                row.getTimestamp("created_at").toInstant(),
                row.getTimestamp("updated_at").toInstant(), row.getLong("version"),
                row.getLong("review_version"),
                row.getInt("manual_line_count"));
    }
}

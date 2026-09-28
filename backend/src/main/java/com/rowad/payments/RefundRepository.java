package com.rowad.payments;

import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.api.MoneyAmount;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Refund persistence while the authoritative order row is locked. */
@Repository
public class RefundRepository {
    private final JdbcTemplate jdbc;

    public RefundRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    record OriginalPayment(UUID id, MoneyAmount netAmount, MoneyAmount vatAmount,
            MoneyAmount grossAmount) {}

    record LockedOrder(UUID id, UUID creatorId, String status, long version,
            OriginalPayment payment) {}

    LockedOrder lock(UUID orderId) {
        List<LockedOrder> rows = jdbc.query("SELECT o.id,o.created_by,o.status,o.version "
                + "FROM sales_order o WHERE o.id=? FOR UPDATE OF o", this::lockedOrder, orderId);
        if (rows.isEmpty()) throw BusinessRuleException.notFound("NOT_FOUND",
                "لم يتم العثور على المورد المطلوب.");
        LockedOrder order = rows.getFirst();
        // A locking SELECT may wait for payment and see its updated order row
        // while a payment joined in that statement's old snapshot is absent.
        List<OriginalPayment> payments = jdbc.query("SELECT "
                + "(SELECT p.id FROM order_payment p WHERE p.order_id=? "
                + "ORDER BY p.paid_at DESC,p.id DESC LIMIT 1) AS id,"
                + "coalesce(sum(net_amount),0)::numeric(16,2) AS net_amount,"
                + "coalesce(sum(vat_amount),0)::numeric(16,2) AS vat_amount,"
                + "coalesce(sum(gross_amount),0)::numeric(16,2) AS gross_amount "
                + "FROM order_payment WHERE order_id=?",
                (rs, ignored) -> rs.getObject("id", UUID.class) == null ? null
                        : new OriginalPayment(rs.getObject("id", UUID.class),
                                money(rs, "net_amount"), money(rs, "vat_amount"),
                                money(rs, "gross_amount")), orderId, orderId);
        return new LockedOrder(order.id(), order.creatorId(), order.status(), order.version(),
                payments.isEmpty() ? null : payments.getFirst());
    }

    void insertRefund(UUID refundId, LockedOrder order, UUID actorId,
            Instant refundedAt, String note) {
        OriginalPayment payment = order.payment();
        jdbc.update("INSERT INTO order_refund(id,order_id,payment_id,confirmed_by,"
                + "refunded_at,net_amount,vat_amount,gross_amount,note) "
                + "VALUES (?,?,?,?,?,?,?,?,?)", refundId, order.id(), payment.id(),
                actorId, java.sql.Timestamp.from(refundedAt), payment.netAmount().value(),
                payment.vatAmount().value(), payment.grossAmount().value(), note);
    }

    void markRefunded(UUID orderId, long expectedVersion) {
        int changed = jdbc.update("UPDATE sales_order SET status='REFUNDED',version=version+1,"
                + "updated_at=GREATEST(updated_at,clock_timestamp()) "
                + "WHERE id=? AND version=? AND status='PAID'",
                orderId, expectedVersion);
        if (changed != 1) throw BusinessRuleException.conflict("REFUND_CONFIRM_CONFLICT",
                "تغير الطلب قبل تسجيل الاسترداد. حدّث الصفحة وحاول مجدداً.");
    }

    private LockedOrder lockedOrder(ResultSet rs, int ignored) throws SQLException {
        return new LockedOrder(rs.getObject("id", UUID.class),
                rs.getObject("created_by", UUID.class), rs.getString("status"),
                rs.getLong("version"), null);
    }

    private static MoneyAmount money(ResultSet rs, String column) throws SQLException {
        return new MoneyAmount(rs.getBigDecimal(column));
    }
}

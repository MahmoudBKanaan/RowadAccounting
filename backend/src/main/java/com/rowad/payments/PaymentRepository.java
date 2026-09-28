package com.rowad.payments;

import com.rowad.documents.OrderDocumentInput;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.api.QuantityAmount;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Financial writes and saved-order snapshot reads while holding the order row lock. */
@Repository
public class PaymentRepository {
    private final JdbcTemplate jdbc;

    public PaymentRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    record LockedOrder(UUID id, UUID creatorId, String status, UUID invoiceId,
            String invoiceNumber, long version, OrderDocumentInput document) {}

    record Collected(MoneyAmount net, MoneyAmount vat, MoneyAmount gross) {}

    Collected collected(UUID orderId) {
        return jdbc.queryForObject("SELECT coalesce(sum(net_amount),0)::numeric(16,2) AS net,"
                + "coalesce(sum(vat_amount),0)::numeric(16,2) AS vat,"
                + "coalesce(sum(gross_amount),0)::numeric(16,2) AS gross "
                + "FROM order_payment WHERE order_id=?", (rs, ignored) ->
                new Collected(new MoneyAmount(rs.getBigDecimal("net")),
                        new MoneyAmount(rs.getBigDecimal("vat")),
                        new MoneyAmount(rs.getBigDecimal("gross"))), orderId);
    }

    LockedOrder lock(UUID orderId) {
        List<LockedHeader> rows = jdbc.query("SELECT o.id,o.number_value,o.created_by,"
                + "creator.display_name AS creator_name,o.created_at,o.customer_name,"
                + "o.customer_phone,o.buyer_vat_number,o.buyer_address,o.billing_type,"
                + "o.buyer_id_type,o.buyer_id_number,o.status,o.invoice_id,"
                + "o.version,o.total_before_discount,"
                + "o.discount_amount,o.net_amount,o.vat_amount,o.gross_total "
                + "FROM sales_order o JOIN app_user creator ON creator.id=o.created_by "
                + "WHERE o.id=? FOR UPDATE OF o",
                this::header, orderId);
        if (rows.isEmpty()) throw missing();
        LockedHeader h = rows.getFirst();
        // Under READ COMMITTED, a locking SELECT can wait for issuance and then
        // see its updated order row while an invoice joined in the original
        // statement snapshot remains invisible. Read that invoice in a fresh
        // statement after the order lock has been acquired.
        String invoiceNumber = h.invoiceId() == null ? null : jdbc.queryForObject(
                "SELECT number FROM invoice WHERE id=?", String.class, h.invoiceId());
        List<OrderDocumentInput.Line> lines = jdbc.query("SELECT position,catalog_item_id,"
                + "category_code_snapshot,category_name_snapshot,kind_snapshot,name_snapshot,"
                + "unit_snapshot,quantity,note,catalog_price_gross_snapshot,"
                + "applied_unit_price_gross,gross_before_discount,discount_amount,"
                + "net_amount,vat_amount,gross_after_discount,vat_rate_pct,item_count,"
                + "length_cm,width_cm,selected_option_labels,line_discount_pct,"
                + "manual_price_used FROM order_line "
                + "WHERE order_id=? ORDER BY position", this::line, orderId);
        OrderDocumentInput document = new OrderDocumentInput(h.id(),
                String.format(Locale.ROOT, "%08d", h.numberValue()), h.creatorName(),
                h.createdAt(), h.customerName(), h.customerPhone(), h.buyerVatNumber(),
                h.buyerAddress(), lines, h.totalBeforeDiscount(), h.discountAmount(),
                h.netAmount(), h.vatAmount(), h.grossTotal(), h.billingType(),
                h.buyerIdType(), h.buyerIdNumber());
        return new LockedOrder(h.id(), h.creatorId(), h.status(), h.invoiceId(),
                invoiceNumber, h.version(), document);
    }

    String actorDisplayName(UUID actorId) {
        return jdbc.queryForObject("SELECT display_name FROM app_user WHERE id=?",
                String.class, actorId);
    }

    void insertPayment(UUID paymentId, LockedOrder order, UUID actorId, Instant paidAt,
            PaymentAllocation.Split amount) {
        jdbc.update("INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,"
                + "net_amount,vat_amount,gross_amount) VALUES (?,?,?,?,?,?,?)",
                paymentId, order.id(), actorId, java.sql.Timestamp.from(paidAt),
                amount.net().value(), amount.vat().value(), amount.gross().value());
    }

    void markPayment(UUID orderId, long expectedVersion, boolean complete) {
        int changed = jdbc.update("UPDATE sales_order SET status=?,version=version+1,"
                + "updated_at=GREATEST(updated_at,clock_timestamp()) WHERE id=? AND version=? "
                + "AND status IN ('PENDING_PAYMENT','PARTIALLY_PAID')",
                complete ? "PAID" : "PARTIALLY_PAID", orderId, expectedVersion);
        if (changed != 1) throw BusinessRuleException.conflict("PAYMENT_CONFIRM_CONFLICT",
                "تغير الطلب قبل تأكيد السداد. حدّث الصفحة وحاول مجدداً.");
    }

    void enqueueReceiptRender(UUID receiptId) {
        jdbc.update("INSERT INTO document_job(id,receipt_id) VALUES (?,?)",
                UUID.randomUUID(), receiptId);
    }

    private record LockedHeader(UUID id, long numberValue, UUID creatorId,
            String creatorName, Instant createdAt, String customerName, String customerPhone,
            String buyerVatNumber, String buyerAddress, String billingType,
            String buyerIdType, String buyerIdNumber, String status, UUID invoiceId,
            long version, MoneyAmount totalBeforeDiscount,
            MoneyAmount discountAmount, MoneyAmount netAmount, MoneyAmount vatAmount,
            MoneyAmount grossTotal) {}

    private LockedHeader header(ResultSet rs, int ignored) throws SQLException {
        return new LockedHeader(rs.getObject("id", UUID.class), rs.getLong("number_value"),
                rs.getObject("created_by", UUID.class), rs.getString("creator_name"),
                rs.getTimestamp("created_at").toInstant(), rs.getString("customer_name"),
                rs.getString("customer_phone"), rs.getString("buyer_vat_number"),
                rs.getString("buyer_address"), rs.getString("billing_type"),
                rs.getString("buyer_id_type"), rs.getString("buyer_id_number"),
                rs.getString("status"),
                rs.getObject("invoice_id", UUID.class), rs.getLong("version"),
                money(rs, "total_before_discount"),
                money(rs, "discount_amount"), money(rs, "net_amount"),
                money(rs, "vat_amount"), money(rs, "gross_total"));
    }

    private OrderDocumentInput.Line line(ResultSet rs, int ignored) throws SQLException {
        return new OrderDocumentInput.Line(rs.getInt("position"),
                rs.getObject("catalog_item_id", UUID.class),
                rs.getString("category_code_snapshot"), rs.getString("category_name_snapshot"),
                rs.getString("kind_snapshot"), rs.getString("name_snapshot"),
                rs.getString("unit_snapshot"), new QuantityAmount(rs.getBigDecimal("quantity")),
                documentNote(rs), money(rs, "catalog_price_gross_snapshot"),
                money(rs, "applied_unit_price_gross"), money(rs, "gross_before_discount"),
                money(rs, "discount_amount"), money(rs, "net_amount"),
                money(rs, "vat_amount"), money(rs, "gross_after_discount"),
                rs.getInt("vat_rate_pct"));
    }

    private static String documentNote(ResultSet rs) throws SQLException {
        StringBuilder note = new StringBuilder();
        if (rs.getString("note") != null) note.append(rs.getString("note"));
        String options = rs.getString("selected_option_labels");
        if (options != null && !options.isBlank()) append(note, "المواصفات: " + options);
        if (rs.getBigDecimal("length_cm") != null) {
            String measures = "العدد: " + rs.getInt("item_count") + "، الطول: "
                    + rs.getBigDecimal("length_cm").toPlainString() + " سم";
            if (rs.getBigDecimal("width_cm") != null)
                measures += "، العرض: " + rs.getBigDecimal("width_cm").toPlainString() + " سم";
            append(note, measures);
        }
        if (rs.getInt("line_discount_pct") > 0)
            append(note, "خصم البند: " + rs.getInt("line_discount_pct") + "٪");
        if (rs.getBoolean("manual_price_used")) append(note, "سعر يدوي — مراجعة المدير");
        return note.isEmpty() ? null : note.toString();
    }

    private static void append(StringBuilder note, String value) {
        if (!note.isEmpty()) note.append("؛ ");
        note.append(value);
    }

    private static MoneyAmount money(ResultSet rs, String column) throws SQLException {
        return new MoneyAmount(rs.getBigDecimal(column));
    }

    private static BusinessRuleException missing() {
        return BusinessRuleException.notFound("NOT_FOUND", "لم يتم العثور على المورد المطلوب.");
    }
}

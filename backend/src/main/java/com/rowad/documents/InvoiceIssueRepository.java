package com.rowad.documents;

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

/** Reads only committed order snapshots while the issuing transaction holds its row lock. */
@Repository
class InvoiceIssueRepository {
    private final JdbcTemplate jdbc;

    InvoiceIssueRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    record LockedOrder(UUID id, UUID creatorId, String status, UUID invoiceId,
            long version, OrderDocumentInput document) {}

    UUID creatorId(UUID orderId) {
        List<UUID> rows = jdbc.query("SELECT created_by FROM sales_order WHERE id=?",
                (rs, ignored) -> rs.getObject(1, UUID.class), orderId);
        if (rows.isEmpty()) throw missing();
        return rows.getFirst();
    }

    LockedOrder lock(UUID orderId) {
        List<LockedHeader> rows = jdbc.query("SELECT o.id,o.number_value,o.created_by,"
                + "creator.display_name AS creator_name,o.created_at,o.customer_name,"
                + "o.customer_phone,o.buyer_vat_number,o.buyer_address,o.status,o.invoice_id,"
                + "o.version,o.total_before_discount,o.discount_amount,o.net_amount,"
                + "o.vat_amount,o.gross_total FROM sales_order o JOIN app_user creator "
                + "ON creator.id=o.created_by WHERE o.id=? FOR UPDATE OF o",
                this::header, orderId);
        if (rows.isEmpty()) throw missing();
        LockedHeader h = rows.getFirst();
        // This read follows the order lock. Edits/deletes and issuance use that same lock.
        List<OrderDocumentInput.Line> lines = jdbc.query("SELECT position,catalog_item_id,"
                + "category_code_snapshot,category_name_snapshot,kind_snapshot,name_snapshot,"
                + "unit_snapshot,quantity,note,catalog_price_gross_snapshot,"
                + "applied_unit_price_gross,gross_before_discount,discount_amount,"
                + "net_amount,vat_amount,gross_after_discount,vat_rate_pct FROM order_line "
                + "WHERE order_id=? ORDER BY position", this::line, orderId);
        OrderDocumentInput document = new OrderDocumentInput(h.id(),
                String.format(Locale.ROOT, "%08d", h.numberValue()), h.creatorName(),
                h.createdAt(), h.customerName(), h.customerPhone(), h.buyerVatNumber(),
                h.buyerAddress(), lines, h.totalBeforeDiscount(), h.discountAmount(),
                h.netAmount(), h.vatAmount(), h.grossTotal());
        return new LockedOrder(h.id(), h.creatorId(), h.status(), h.invoiceId(),
                h.version(), document);
    }

    record Existing(UUID id, String number, UUID issuedBy, Instant issuedAt, String renderState) {}

    Existing existing(UUID invoiceId) {
        List<Existing> rows = jdbc.query("SELECT id,number,issued_by,issued_at,render_state "
                + "FROM invoice WHERE id=?", (rs, ignored) -> new Existing(
                rs.getObject(1, UUID.class), rs.getString(2),
                rs.getObject(3, UUID.class), rs.getTimestamp(4).toInstant(),
                rs.getString(5)), invoiceId);
        if (rows.size() != 1) throw new IllegalStateException("Issued invoice link is missing");
        return rows.getFirst();
    }

    String actorDisplayName(UUID actorId) {
        return jdbc.queryForObject("SELECT display_name FROM app_user WHERE id=?",
                String.class, actorId);
    }

    void link(UUID orderId, UUID invoiceId, long expectedVersion) {
        int changed = jdbc.update("UPDATE sales_order SET invoice_id=?,version=version+1,"
                + "updated_at=GREATEST(updated_at,clock_timestamp()) WHERE id=? AND invoice_id IS NULL "
                + "AND version=? AND status IN ('PENDING_PAYMENT','PAID')",
                invoiceId, orderId, expectedVersion);
        if (changed != 1) throw BusinessRuleException.conflict("INVOICE_ISSUE_CONFLICT",
                "تغير الطلب قبل إصدار الفاتورة. حدّث الصفحة وحاول مجدداً.");
    }

    void enqueueRender(UUID invoiceId) {
        jdbc.update("INSERT INTO document_job(id,invoice_id) VALUES (?,?)",
                UUID.randomUUID(), invoiceId);
    }

    private record LockedHeader(UUID id, long numberValue, UUID creatorId,
            String creatorName, Instant createdAt, String customerName, String customerPhone,
            String buyerVatNumber, String buyerAddress, String status, UUID invoiceId,
            long version, MoneyAmount totalBeforeDiscount, MoneyAmount discountAmount,
            MoneyAmount netAmount, MoneyAmount vatAmount, MoneyAmount grossTotal) {}

    private LockedHeader header(ResultSet rs, int ignored) throws SQLException {
        return new LockedHeader(rs.getObject("id", UUID.class), rs.getLong("number_value"),
                rs.getObject("created_by", UUID.class), rs.getString("creator_name"),
                rs.getTimestamp("created_at").toInstant(), rs.getString("customer_name"),
                rs.getString("customer_phone"), rs.getString("buyer_vat_number"),
                rs.getString("buyer_address"), rs.getString("status"),
                rs.getObject("invoice_id", UUID.class), rs.getLong("version"),
                money(rs, "total_before_discount"), money(rs, "discount_amount"),
                money(rs, "net_amount"), money(rs, "vat_amount"), money(rs, "gross_total"));
    }

    private OrderDocumentInput.Line line(ResultSet rs, int ignored) throws SQLException {
        return new OrderDocumentInput.Line(rs.getInt("position"),
                rs.getObject("catalog_item_id", UUID.class),
                rs.getString("category_code_snapshot"), rs.getString("category_name_snapshot"),
                rs.getString("kind_snapshot"), rs.getString("name_snapshot"),
                rs.getString("unit_snapshot"), new QuantityAmount(rs.getBigDecimal("quantity")),
                rs.getString("note"), money(rs, "catalog_price_gross_snapshot"),
                money(rs, "applied_unit_price_gross"), money(rs, "gross_before_discount"),
                money(rs, "discount_amount"), money(rs, "net_amount"),
                money(rs, "vat_amount"), money(rs, "gross_after_discount"),
                rs.getInt("vat_rate_pct"));
    }

    private static MoneyAmount money(ResultSet rs, String column) throws SQLException {
        return new MoneyAmount(rs.getBigDecimal(column));
    }

    private static BusinessRuleException missing() {
        return BusinessRuleException.notFound("NOT_FOUND", "لم يتم العثور على المورد المطلوب.");
    }
}

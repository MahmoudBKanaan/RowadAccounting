package com.rowad.orders;

import com.rowad.orders.pricing.PricedLine;
import com.rowad.orders.pricing.PricedOrder;
import com.rowad.orders.pricing.PricingModeResolver.CatalogSnapshot;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import com.rowad.operations.BusinessRuleException;

/** Writes a complete order aggregate; the caller owns the command transaction. */
@Repository
public class OrderRepository {
    private final JdbcTemplate jdbc;

    public OrderRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record Created(Instant createdAt, Instant updatedAt, long version) {}
    public record Updated(long numberValue, Instant updatedAt, long version) {}

    /** The database cascades only draft lines; documents/payments retain RESTRICT FKs. */
    public long deleteDraft(UUID orderId, UUID creatorId, long expectedVersion) {
        List<Long> deleted = jdbc.query("DELETE FROM sales_order WHERE id=? AND created_by=? "
                + "AND version=? AND status='PENDING_PAYMENT' AND invoice_id IS NULL "
                + "RETURNING number_value", (row, index) -> row.getLong(1),
                orderId, creatorId, expectedVersion);
        if (deleted.size() != 1) throw BusinessRuleException.conflict("ORDER_CHANGED",
                "تغير الطلب منذ فتحه. حدّث الصفحة وحاول مجدداً.");
        return deleted.getFirst();
    }

    public Created insert(UUID id, long number, UUID actor, String customerName,
            String customerPhone, BuyerBilling buyer,
            PricedOrder priced) {
        return jdbc.queryForObject("INSERT INTO sales_order (id,number_value,created_by,"
                + "customer_name,customer_phone,buyer_vat_number,buyer_address,"
                + "billing_type,buyer_id_type,buyer_id_number,buyer_street,"
                + "buyer_building_number,buyer_district,buyer_city,buyer_postal_code,"
                + "buyer_country_code,status,"
                + "pricing_mode,discount_pct,total_before_discount,discount_amount,"
                + "net_amount,vat_amount,gross_total,manual_review_required,review_status) VALUES ("
                + "?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,"
                + "'PENDING_PAYMENT',?,?,?,?,?,?,?,?,?) RETURNING created_at,updated_at,version",
                (row, index) -> new Created(row.getTimestamp(1).toInstant(),
                        row.getTimestamp(2).toInstant(), row.getLong(3)),
                id, number, actor, customerName, customerPhone, buyer.vatNumber(),
                buyer.address(), buyer.billingType(), buyer.idType(), buyer.idNumber(),
                buyer.street(), buyer.buildingNumber(), buyer.district(), buyer.city(),
                buyer.postalCode(), buyer.countryCode(),
                priced.mode().name(), priced.discountPercent(), priced.totalBeforeDiscount(),
                priced.discountAmount(), priced.netAmount(), priced.vatAmount(),
                priced.grossTotal(), review(priced), review(priced) ? "PENDING" : "NONE");
    }

    public void insertLines(UUID orderId, List<PricedLine> priced,
            List<CatalogSnapshot> snapshots, List<String> notes) {
        if (priced.size() != snapshots.size() || priced.size() != notes.size()) {
            throw new IllegalArgumentException("Order line snapshots are incomplete");
        }
        for (int index = 0; index < priced.size(); index++) {
            insertLine(UUID.randomUUID(), 0, orderId, priced.get(index),
                    snapshots.get(index), notes.get(index));
        }
    }

    /** Caller already holds the order FOR UPDATE and has rechecked OrderPolicy. */
    public Updated replaceDraft(UUID orderId, long expectedVersion, UUID actor,
            String customerName,
            String customerPhone, BuyerBilling buyer,
            PricedOrder priced, List<CatalogSnapshot> snapshots,
            List<String> notes, List<UUID> retainedLineIds) {
        if (priced.lines().size() != snapshots.size()
                || priced.lines().size() != notes.size()
                || priced.lines().size() != retainedLineIds.size()) {
            throw new IllegalArgumentException("Order line snapshots are incomplete");
        }
        Map<UUID, Long> oldVersions = new HashMap<>();
        String previousReview = jdbc.queryForObject(
                "SELECT review_status FROM sales_order WHERE id=?", String.class, orderId);
        jdbc.query("SELECT id,version FROM order_line WHERE order_id=? FOR UPDATE",
                (org.springframework.jdbc.core.RowCallbackHandler) row ->
                        oldVersions.put(row.getObject(1, UUID.class), row.getLong(2)), orderId);
        List<Updated> changed = jdbc.query("UPDATE sales_order SET customer_name=?,"
                + "customer_phone=?,buyer_vat_number=?,buyer_address=?,billing_type=?,"
                + "buyer_id_type=?,buyer_id_number=?,buyer_street=?,buyer_building_number=?,"
                + "buyer_district=?,buyer_city=?,buyer_postal_code=?,buyer_country_code=?,"
                + "pricing_mode=?,"
                + "discount_pct=?,total_before_discount=?,discount_amount=?,net_amount=?,"
                + "vat_amount=?,gross_total=?,manual_review_required=?,review_status=?,"
                + "review_note=NULL,reviewed_by=NULL,reviewed_at=NULL,"
                + "updated_at=CURRENT_TIMESTAMP,version=version+1,"
                + "review_version=review_version+1 "
                + "WHERE id=? AND version=? AND status='PENDING_PAYMENT' AND invoice_id IS NULL "
                + "RETURNING number_value,updated_at,version",
                (row, index) -> new Updated(row.getLong(1),
                        row.getTimestamp(2).toInstant(), row.getLong(3)),
                customerName, customerPhone, buyer.vatNumber(), buyer.address(),
                buyer.billingType(), buyer.idType(), buyer.idNumber(), buyer.street(),
                buyer.buildingNumber(), buyer.district(), buyer.city(), buyer.postalCode(),
                buyer.countryCode(),
                priced.mode().name(), priced.discountPercent(), priced.totalBeforeDiscount(),
                priced.discountAmount(), priced.netAmount(), priced.vatAmount(),
                priced.grossTotal(), review(priced), review(priced) ? "PENDING" : "NONE",
                orderId, expectedVersion);
        if (changed.size() != 1) {
            throw BusinessRuleException.conflict("ORDER_CHANGED",
                    "تغير الطلب منذ فتحه. حدّث الصفحة وحاول مجدداً.");
        }
        if ("ACCEPTED".equals(previousReview) || "INVESTIGATING".equals(previousReview)) {
            jdbc.update("INSERT INTO order_review_event "
                    + "(id,order_id,actor_id,action,order_version) VALUES (?,?,?,'RESET',?)",
                    UUID.randomUUID(), orderId, actor, changed.getFirst().version());
        }
        jdbc.update("DELETE FROM order_line WHERE order_id=?", orderId);
        for (int index = 0; index < priced.lines().size(); index++) {
            UUID retained = retainedLineIds.get(index);
            if (retained != null && !oldVersions.containsKey(retained)) {
                throw BusinessRuleException.conflict("ORDER_LINE_CHANGED",
                        "تغيرت بنود الطلب. حدّث الصفحة وحاول مجدداً.");
            }
            insertLine(retained == null ? UUID.randomUUID() : retained,
                    retained == null ? 0 : oldVersions.get(retained) + 1,
                    orderId, priced.lines().get(index), snapshots.get(index), notes.get(index));
        }
        return changed.getFirst();
    }

    private void insertLine(UUID lineId, long version, UUID orderId, PricedLine line,
            CatalogSnapshot catalog, String note) {
        if (!line.catalogItemId().equals(catalog.catalogItemId())) {
            throw new IllegalArgumentException("Order line catalog mismatch");
        }
        jdbc.update("INSERT INTO order_line (id,order_id,position,catalog_item_id,"
                    + "category_id,category_code_snapshot,category_name_snapshot,kind_snapshot,"
                    + "name_snapshot,unit_snapshot,catalog_price_gross_snapshot,"
                    + "applied_unit_price_gross,quantity,note,vat_rate_pct,gross_before_discount,"
                    + "discount_amount,net_amount,vat_amount,gross_after_discount,"
                    + "catalog_version_snapshot,version,item_count,length_cm,width_cm,"
                    + "fixed_addon_gross,line_discount_pct,manual_price_used,"
                    + "selected_option_ids,selected_option_labels) "
                    + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    lineId, orderId, line.position(), catalog.catalogItemId(),
                    catalog.categoryId(), catalog.categoryCode(), catalog.categoryNameAr(),
                    catalog.kind().name(), catalog.nameAr(), catalog.unit(),
                    line.catalogUnitGross(), line.appliedUnitGross(), line.quantity(),
                    note, line.vatRatePercent(), line.grossBeforeDiscount(),
                    line.discountAmount(), line.netAmount(), line.vatAmount(),
                    line.grossAfterDiscount(), catalog.catalogVersion(), version,
                    line.itemCount(), line.lengthCm(), line.widthCm(),
                    line.fixedAddonGross(), line.lineDiscountPercent(),
                    line.manualPriceUsed(), line.selectedOptionIds(),
                    line.selectedOptionLabels());
    }

    private static boolean review(PricedOrder order) {
        return order.mode() == PricingMode.MANUAL
                || order.lines().stream().anyMatch(PricedLine::manualPriceUsed);
    }
}

package com.rowad.orders;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.AuthorizationPolicy.Actor;
import com.rowad.identity.AuthorizationPolicy.ReadScope;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.api.ApiPage;
import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.shared.api.UtcTimestamp;
import com.rowad.shared.validation.OrderListQuery;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Server-scoped order projections; no unrestricted rows reach a caller. */
@Service
public class OrderQueryService {
    private static final String BASE = " FROM sales_order o JOIN app_user creator "
            + "ON creator.id=o.created_by LEFT JOIN invoice inv ON inv.id=o.invoice_id ";
    private static final String SUMMARY = "SELECT o.id,o.number_value,o.created_by,"
            + "creator.display_name AS creator_name,o.customer_name,o.customer_phone,"
            + "o.status,o.invoice_id,inv.number AS invoice_number,inv.issued_at,"
            + "o.net_amount,o.vat_amount,o.gross_total,o.created_at,o.updated_at,o.version,"
            + "o.manual_review_required,o.review_status,"
            + "coalesce((SELECT sum(p.gross_amount) FROM order_payment p "
            + "WHERE p.order_id=o.id),0)::numeric(16,2) AS paid_total,"
            + "EXISTS (SELECT 1 FROM task_order_line_claim claim "
            + "JOIN order_line line ON line.id=claim.order_line_id "
            + "WHERE line.order_id=o.id) AS has_claims,"
            + "EXISTS (SELECT 1 FROM order_review_event review "
            + "WHERE review.order_id=o.id) AS has_reviews ";
    private static final String DETAIL = "SELECT o.id,o.number_value,o.created_by,"
            + "creator.display_name AS creator_name,o.customer_name,o.customer_phone,"
            + "o.buyer_vat_number,o.buyer_address,o.billing_type,o.buyer_id_type,"
            + "o.buyer_id_number,o.buyer_street,o.buyer_building_number,o.buyer_district,"
            + "o.buyer_city,o.buyer_postal_code,o.buyer_country_code,"
            + "o.status,o.pricing_mode,o.discount_pct,"
            + "o.total_before_discount,o.discount_amount,o.net_amount,o.vat_amount,"
            + "o.gross_total,o.created_at,o.updated_at,o.version,o.invoice_id,"
            + "inv.number AS invoice_number,inv.issued_by,inv.issued_at,"
            + "o.manual_review_required,o.review_status ";

    private final AuthorizationPolicy authorization;
    private final NamedParameterJdbcTemplate sql;
    private final OrderPolicy policy;

    public OrderQueryService(AuthorizationPolicy authorization,
            NamedParameterJdbcTemplate sql, OrderPolicy policy) {
        this.authorization = authorization;
        this.sql = sql;
        this.policy = policy;
    }

    public record Summary(UUID id, OrderNumber number, UUID createdBy,
            String creatorName, String customerName, String customerPhone,
            String status, boolean invoiceIssued, UUID invoiceId,
            String invoiceNumber, UtcTimestamp issuedAt, MoneyAmount netAmount,
            MoneyAmount vatAmount, MoneyAmount grossTotal, MoneyAmount paidTotal,
            MoneyAmount remainingBalance,
            UtcTimestamp createdAt, UtcTimestamp updatedAt, long version,
            boolean manualReviewRequired, String reviewStatus,
            List<OrderService.ActionHint> availableActions) {
        public Summary { availableActions = List.copyOf(availableActions); }
    }

    public record SavedLine(UUID id, int position, UUID catalogItemId, Long catalogVersion,
            UUID categoryId, String categoryCode, String categoryNameAr, String kind,
            String nameAr, String unit, MoneyAmount catalogUnitGross,
            MoneyAmount appliedUnitGross, QuantityAmount quantity, String note,
            int vatRatePercent, MoneyAmount grossBeforeDiscount,
            MoneyAmount discountAmount, MoneyAmount netAmount, MoneyAmount vatAmount,
            MoneyAmount grossAfterDiscount, int itemCount,
            java.math.BigDecimal lengthCm, java.math.BigDecimal widthCm,
            int lineDiscountPercent, boolean manualPriceUsed,
            String selectedOptionIds, String selectedOptionLabels,
            UUID taskId, String taskDisplayNumber, String taskStatus) {}

    public record InvoiceInfo(UUID id, String number, UUID issuedBy,
            UtcTimestamp issuedAt) {}

    public record PaymentInfo(UUID id, UUID confirmedBy, String confirmedByName,
            UtcTimestamp paidAt,
            MoneyAmount netAmount, MoneyAmount vatAmount, MoneyAmount grossAmount,
            UUID receiptId, String receiptNumber) {}

    public record RefundInfo(UUID id, UUID confirmedBy, String confirmedByName,
            UtcTimestamp refundedAt, String note, MoneyAmount netAmount, MoneyAmount vatAmount,
            MoneyAmount grossAmount) {}

    public record Detail(UUID id, OrderNumber number, UUID createdBy,
            String creatorName, String customerName, String customerPhone,
            String buyerVatNumber, String buyerAddress, String billingType,
            String buyerIdType, String buyerIdNumber, String buyerStreet,
            String buyerBuildingNumber, String buyerDistrict, String buyerCity,
            String buyerPostalCode, String buyerCountryCode, String status,
            String pricingMode, int discountPercent, boolean manualReviewRequired,
            String reviewStatus,
            boolean invoiceIssued,
            InvoiceInfo invoice, PaymentInfo payment, List<PaymentInfo> payments,
            MoneyAmount paidTotal, MoneyAmount remainingBalance, RefundInfo refund,
            List<SavedLine> lines, MoneyAmount totalBeforeDiscount,
            MoneyAmount discountAmount, MoneyAmount netAmount, MoneyAmount vatAmount,
            MoneyAmount grossTotal, UtcTimestamp createdAt, UtcTimestamp updatedAt,
            long version, List<OrderService.ActionHint> availableActions) {
        public Detail {
            lines = List.copyOf(lines);
            payments = List.copyOf(payments);
            availableActions = List.copyOf(availableActions);
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ApiPage<Summary> list(OrderListQuery filter) {
        Actor actor = authorization.currentActor();
        ReadScope scope = authorization.orderReadScope(actor);
        MapSqlParameterSource params = filter.bindings().addValue("actorId", actor.id());
        String where = where(filter, scope);
        Long total = sql.queryForObject("SELECT count(*) FROM sales_order o" + where,
                params, Long.class);
        String direction = filter.page().direction().name();
        String ordering = "o." + filter.page().sortField().sqlColumn() + " " + direction
                + ",o.id " + direction;
        List<Summary> items = sql.query(SUMMARY + BASE + where + " ORDER BY " + ordering
                + " LIMIT :limit OFFSET :offset", params, (rs, index) -> summary(rs, actor));
        return new ApiPage<>(items, filter.page().page(), filter.page().size(),
                total == null ? 0 : total);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Detail detail(UUID id) {
        Actor actor = authorization.currentActor();
        ReadScope scope = authorization.orderReadScope(actor);
        MapSqlParameterSource params = new MapSqlParameterSource("id", id)
                .addValue("actorId", actor.id());
        List<DetailRow> found = sql.query(DETAIL + BASE + " WHERE o.id=:id"
                + ownScope(scope), params, this::detailRow);
        if (found.isEmpty()) throw BusinessRuleException.notFound("NOT_FOUND",
                "لم يتم العثور على المورد المطلوب.");
        DetailRow row = found.getFirst();
        List<SavedLine> lines = sql.query("SELECT l.id,l.position,l.catalog_item_id,"
                + "l.catalog_version_snapshot,l.category_id,l.category_code_snapshot,"
                + "l.category_name_snapshot,l.kind_snapshot,l.name_snapshot,l.unit_snapshot,"
                + "l.catalog_price_gross_snapshot,l.applied_unit_price_gross,l.quantity,"
                + "l.note,l.vat_rate_pct,l.gross_before_discount,l.discount_amount,"
                + "l.net_amount,l.vat_amount,l.gross_after_discount,l.item_count,"
                + "l.length_cm,l.width_cm,l.line_discount_pct,l.manual_price_used,"
                + "o.pricing_mode AS order_pricing_mode,"
                + "l.selected_option_ids,l.selected_option_labels,"
                + "task.id AS task_id,task.display_number AS task_display_number,"
                + "task.status AS task_status FROM order_line l "
                + "JOIN sales_order o ON o.id=l.order_id "
                + "LEFT JOIN task_order_line link ON link.order_line_id=l.id "
                + "LEFT JOIN production_task task ON task.id=link.task_id WHERE o.id=:id"
                + ownScope(scope) + " ORDER BY l.position", params, this::line);
        List<PaymentInfo> payments = sql.query("SELECT p.id,p.confirmed_by,"
                + "payment_actor.display_name AS confirmed_by_name,p.paid_at,"
                + "p.net_amount,p.vat_amount,p.gross_amount,"
                + "receipt.id AS receipt_id,receipt.number AS receipt_number FROM order_payment p "
                + "JOIN sales_order o ON o.id=p.order_id "
                + "JOIN app_user payment_actor ON payment_actor.id=p.confirmed_by "
                + "LEFT JOIN receipt ON receipt.payment_id=p.id WHERE o.id=:id"
                + ownScope(scope) + " ORDER BY receipt.number_value,p.id", params, (rs, index) -> new PaymentInfo(
                        rs.getObject("id", UUID.class), rs.getObject("confirmed_by", UUID.class),
                        rs.getString("confirmed_by_name"),
                        new UtcTimestamp(rs.getTimestamp("paid_at").toInstant()),
                        money(rs, "net_amount"), money(rs, "vat_amount"),
                        money(rs, "gross_amount"),
                        rs.getObject("receipt_id", UUID.class), rs.getString("receipt_number")));
        List<RefundInfo> refunds = sql.query("SELECT r.id,r.confirmed_by,"
                + "refund_actor.display_name AS confirmed_by_name,r.refunded_at,"
                + "r.note,r.net_amount,r.vat_amount,r.gross_amount FROM order_refund r "
                + "JOIN sales_order o ON o.id=r.order_id "
                + "JOIN app_user refund_actor ON refund_actor.id=r.confirmed_by WHERE o.id=:id"
                + ownScope(scope), params, (rs, index) -> new RefundInfo(
                        rs.getObject("id", UUID.class), rs.getObject("confirmed_by", UUID.class),
                        rs.getString("confirmed_by_name"),
                        new UtcTimestamp(rs.getTimestamp("refunded_at").toInstant()),
                        rs.getString("note"), money(rs, "net_amount"),
                        money(rs, "vat_amount"), money(rs, "gross_amount")));
        OrderPolicy.Facts facts = new OrderPolicy.Facts(row.id(), row.createdBy(),
                OrderStatus.valueOf(row.status()), row.invoice() == null ? null : row.invoice().id(),
                row.version());
        return new Detail(row.id(), row.number(), row.createdBy(), row.creatorName(),
                row.customerName(), row.customerPhone(), row.buyerVatNumber(),
                row.buyerAddress(), row.billingType(), row.buyerIdType(), row.buyerIdNumber(),
                row.buyerStreet(), row.buyerBuildingNumber(), row.buyerDistrict(),
                row.buyerCity(), row.buyerPostalCode(), row.buyerCountryCode(),
                row.status(), row.pricingMode(), row.discountPercent(),
                row.manualReviewRequired(), row.reviewStatus(),
                row.invoice() != null, row.invoice(),
                payments.isEmpty() ? null : payments.getLast(), payments,
                new MoneyAmount(payments.stream().map(p -> p.grossAmount().value())
                        .reduce(new BigDecimal("0.00"), BigDecimal::add)),
                new MoneyAmount(row.grossTotal().value().subtract(payments.stream()
                        .map(p -> p.grossAmount().value())
                        .reduce(new BigDecimal("0.00"), BigDecimal::add))),
                optional(refunds),
                lines, row.totalBeforeDiscount(), row.discountAmount(), row.netAmount(),
                row.vatAmount(), row.grossTotal(), row.createdAt(), row.updatedAt(),
                row.version(), policy.availableActions(actor, facts).stream()
                        .map(OrderService.ActionHint::from).toList());
    }

    private static <T> T optional(List<T> values) {
        if (values.size() > 1) throw new IllegalStateException("Duplicate financial event");
        return values.isEmpty() ? null : values.getFirst();
    }

    private static String ownScope(ReadScope scope) {
        return scope == ReadScope.OWN ? " AND o.created_by=:actorId" : "";
    }

    private static String where(OrderListQuery filter, ReadScope scope) {
        StringBuilder where = new StringBuilder(" WHERE 1=1").append(ownScope(scope));
        if (filter.status() != null) where.append(" AND o.status=:statusFilter");
        if (filter.customerPhone() != null) where.append(" AND o.customer_phone=:phoneFilter");
        if (filter.createdFrom() != null) where.append(" AND o.created_at>=:createdFrom");
        if (filter.createdTo() != null) where.append(" AND o.created_at<:createdTo");
        if (filter.creatorId() != null) where.append(" AND o.created_by=:creatorFilter");
        if (filter.itemId() != null) where.append(" AND EXISTS (SELECT 1 FROM order_line l "
                + "WHERE l.order_id=o.id AND l.catalog_item_id=:itemFilter)");
        if ("ISSUED".equals(filter.issueState())) where.append(" AND o.invoice_id IS NOT NULL");
        if ("UNISSUED".equals(filter.issueState())) where.append(" AND o.invoice_id IS NULL");
        if (filter.page().search() != null) where.append(" AND (o.customer_name ILIKE :searchPattern "
                + "OR lpad(o.number_value::text,8,'0') LIKE :searchPattern "
                + "OR o.customer_phone LIKE :searchPhonePattern)");
        return where.toString();
    }

    private Summary summary(ResultSet rs, Actor actor) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        UUID createdBy = rs.getObject("created_by", UUID.class);
        UUID invoiceId = rs.getObject("invoice_id", UUID.class);
        String status = rs.getString("status");
        long version = rs.getLong("version");
        OrderPolicy.Facts facts = new OrderPolicy.Facts(id, createdBy,
                OrderStatus.valueOf(status), invoiceId, version);
        return new Summary(id, new OrderNumber(rs.getLong("number_value")),
                createdBy, rs.getString("creator_name"),
                rs.getString("customer_name"), rs.getString("customer_phone"),
                status, invoiceId != null, invoiceId, rs.getString("invoice_number"),
                timestamp(rs, "issued_at"), money(rs, "net_amount"),
                money(rs, "vat_amount"), money(rs, "gross_total"),
                money(rs, "paid_total"), new MoneyAmount(
                        rs.getBigDecimal("gross_total").subtract(rs.getBigDecimal("paid_total"))),
                timestamp(rs, "created_at"), timestamp(rs, "updated_at"),
                version, rs.getBoolean("manual_review_required"),
                rs.getString("review_status"),
                policy.availableActions(actor, facts, rs.getBoolean("has_claims"),
                        rs.getBoolean("has_reviews")).stream()
                        .map(OrderService.ActionHint::from).toList());
    }

    private record DetailRow(UUID id, OrderNumber number, UUID createdBy,
            String creatorName, String customerName, String customerPhone,
            String buyerVatNumber, String buyerAddress, String billingType,
            String buyerIdType, String buyerIdNumber, String buyerStreet,
            String buyerBuildingNumber, String buyerDistrict, String buyerCity,
            String buyerPostalCode, String buyerCountryCode, String status,
            String pricingMode, int discountPercent, boolean manualReviewRequired,
            String reviewStatus,
            InvoiceInfo invoice,
            MoneyAmount totalBeforeDiscount, MoneyAmount discountAmount,
            MoneyAmount netAmount, MoneyAmount vatAmount, MoneyAmount grossTotal,
            UtcTimestamp createdAt, UtcTimestamp updatedAt, long version) {}

    private DetailRow detailRow(ResultSet rs, int index) throws SQLException {
        UUID invoiceId = rs.getObject("invoice_id", UUID.class);
        InvoiceInfo invoice = invoiceId == null ? null : new InvoiceInfo(invoiceId,
                rs.getString("invoice_number"), rs.getObject("issued_by", UUID.class),
                timestamp(rs, "issued_at"));
        return new DetailRow(rs.getObject("id", UUID.class),
                new OrderNumber(rs.getLong("number_value")),
                rs.getObject("created_by", UUID.class), rs.getString("creator_name"),
                rs.getString("customer_name"), rs.getString("customer_phone"),
                rs.getString("buyer_vat_number"), rs.getString("buyer_address"),
                rs.getString("billing_type"), rs.getString("buyer_id_type"),
                rs.getString("buyer_id_number"), rs.getString("buyer_street"),
                rs.getString("buyer_building_number"), rs.getString("buyer_district"),
                rs.getString("buyer_city"), rs.getString("buyer_postal_code"),
                rs.getString("buyer_country_code"),
                rs.getString("status"), rs.getString("pricing_mode"),
                rs.getInt("discount_pct"), rs.getBoolean("manual_review_required"),
                rs.getString("review_status"), invoice,
                money(rs, "total_before_discount"), money(rs, "discount_amount"),
                money(rs, "net_amount"), money(rs, "vat_amount"),
                money(rs, "gross_total"), timestamp(rs, "created_at"),
                timestamp(rs, "updated_at"), rs.getLong("version"));
    }

    private SavedLine line(ResultSet rs, int index) throws SQLException {
        return new SavedLine(rs.getObject("id", UUID.class), rs.getInt("position"),
                rs.getObject("catalog_item_id", UUID.class),
                rs.getObject("catalog_version_snapshot", Long.class),
                rs.getObject("category_id", UUID.class), rs.getString("category_code_snapshot"),
                rs.getString("category_name_snapshot"), rs.getString("kind_snapshot"),
                rs.getString("name_snapshot"), rs.getString("unit_snapshot"),
                money(rs, "catalog_price_gross_snapshot"),
                money(rs, "applied_unit_price_gross"),
                new QuantityAmount(rs.getBigDecimal("quantity")), rs.getString("note"),
                rs.getInt("vat_rate_pct"), money(rs, "gross_before_discount"),
                money(rs, "discount_amount"), money(rs, "net_amount"),
                money(rs, "vat_amount"), money(rs, "gross_after_discount"),
                rs.getInt("item_count"), rs.getBigDecimal("length_cm"),
                rs.getBigDecimal("width_cm"), rs.getInt("line_discount_pct"),
                rs.getBoolean("manual_price_used")
                        || "MANUAL".equals(rs.getString("order_pricing_mode")),
                rs.getString("selected_option_ids"),
                rs.getString("selected_option_labels"),
                rs.getObject("task_id", UUID.class), rs.getString("task_display_number"),
                rs.getString("task_status"));
    }

    private static MoneyAmount money(ResultSet rs, String name) throws SQLException {
        return new MoneyAmount(rs.getBigDecimal(name));
    }

    private static UtcTimestamp timestamp(ResultSet rs, String name) throws SQLException {
        var value = rs.getTimestamp(name);
        return value == null ? null : new UtcTimestamp(value.toInstant());
    }
}

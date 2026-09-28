package com.rowad.reporting;

import com.rowad.reporting.ReportPeriodResolver.Period;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Saved whole-order values: item filtering selects orders, not matching-line sums. */
@Service
public class OrderRegisterQuery {
    private final NamedParameterJdbcTemplate jdbc;
    private final JdbcTemplate clock;

    public OrderRegisterQuery(NamedParameterJdbcTemplate jdbc, JdbcTemplate clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ,
            propagation = Propagation.REQUIRED)
    public ReportResult read(ReportRegistry.Definition definition, ReportFilter filter, Period period) {
        Objects.requireNonNull(definition);
        if (!definition.key().equals("order-register")) throw new IllegalArgumentException("Report type");
        Instant asOf = clock.queryForObject("SELECT transaction_timestamp()", Timestamp.class).toInstant();
        OrderReportPredicate scope = new OrderReportPredicate(period, filter, true);
        String from = " FROM sales_order o LEFT JOIN LATERAL (SELECT "
                + "coalesce(sum(p.gross_amount),0) AS paid_total FROM order_payment p "
                + "WHERE p.order_id=o.id) payments ON true ";
        String where = scope.sql();
        Map<String, Object> totals = jdbc.queryForObject("SELECT count(*) AS order_count,"
                + "coalesce(sum(o.discount_amount),0) AS discount,"
                + "coalesce(sum(o.net_amount),0) AS net,"
                + "coalesce(sum(o.vat_amount),0) AS vat,"
                + "coalesce(sum(o.gross_total),0) AS gross,"
                + "coalesce(sum(payments.paid_total),0) AS paid_total,"
                + "coalesce(sum(CASE WHEN o.status='REFUNDED' THEN 0 "
                + "ELSE o.gross_total-payments.paid_total END),0) AS remaining_balance"
                + from + where,
                scope.parameters(), (rs, index) -> {
                    Map<String, Object> values = new LinkedHashMap<>();
                    values.put("orderCount", rs.getLong("order_count"));
                    values.put("discount", money(rs.getBigDecimal("discount")));
                    values.put("net", money(rs.getBigDecimal("net")));
                    values.put("vat", money(rs.getBigDecimal("vat")));
                    values.put("gross", money(rs.getBigDecimal("gross")));
                    values.put("paidTotal", money(rs.getBigDecimal("paid_total")));
                    values.put("remainingBalance", money(rs.getBigDecimal("remaining_balance")));
                    return values;
                });
        long count = (Long) totals.get("orderCount");
        scope.parameters().addValue("limit", filter.size())
                .addValue("offset", (long) filter.page() * filter.size());
        List<Map<String, Object>> rows = jdbc.query("SELECT o.id,o.number_value,"
                + "u.display_name AS creator,o.customer_name,o.customer_phone,o.status,"
                + "o.invoice_id,o.discount_amount,o.net_amount,o.vat_amount,o.gross_total,"
                + "payments.paid_total,CASE WHEN o.status='REFUNDED' THEN 0 "
                + "ELSE o.gross_total-payments.paid_total END AS remaining_balance,"
                + "o.created_at,i.issued_at,o.updated_at"
                + from + "JOIN app_user u ON u.id=o.created_by "
                + "LEFT JOIN invoice i ON i.id=o.invoice_id " + where
                + "ORDER BY o.created_at DESC,o.id DESC LIMIT :limit OFFSET :offset",
                scope.parameters(), (rs, index) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getObject("id").toString());
                    row.put("number", String.format(java.util.Locale.ROOT, "%08d", rs.getLong("number_value")));
                    row.put("creator", rs.getString("creator"));
                    row.put("customer", rs.getString("customer_name"));
                    row.put("customerPhone", rs.getString("customer_phone"));
                    row.put("status", rs.getString("status"));
                    row.put("issued", rs.getObject("invoice_id") != null);
                    row.put("discount", money(rs.getBigDecimal("discount_amount")));
                    row.put("net", money(rs.getBigDecimal("net_amount")));
                    row.put("vat", money(rs.getBigDecimal("vat_amount")));
                    row.put("gross", money(rs.getBigDecimal("gross_total")));
                    row.put("paidTotal", money(rs.getBigDecimal("paid_total")));
                    row.put("remainingBalance", money(rs.getBigDecimal("remaining_balance")));
                    row.put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
                    row.put("issuedAt", timestamp(rs.getTimestamp("issued_at")));
                    row.put("updatedAt", rs.getTimestamp("updated_at").toInstant().toString());
                    return row;
                });
        Map<String, String> description = description(definition, filter, asOf);
        description.put("معنى السداد", "السداد المسجل مجموع الدفعات التاريخية، بما فيها الطلبات "
                + "المستردة؛ المتبقي صفر بعد الاسترداد. استخدم المركز المالي للمدفوع الحالي.");
        return new ReportResult(definition.key(), definition.label(), definition.columns(),
                definition.summaries(), rows, totals, description,
                filter.dateBasis(), definition.dateBases().get(filter.dateBasis()),
                filter.page(), filter.size(), count);
    }

    static Map<String, String> description(ReportRegistry.Definition definition,
            ReportFilter filter, Instant asOf) {
        Map<String, String> details = new LinkedHashMap<>();
        details.put("أساس التاريخ", definition.dateBases().get(filter.dateBasis()));
        if (filter.from() != null) details.put("من تاريخ", filter.from().toString());
        if (filter.to() != null) details.put("إلى تاريخ", filter.to().toString());
        filter.values().forEach((key, value) -> details.put(definition.filters().get(key), value));
        if (filter.values().containsKey("itemId")) details.put("احتساب الصنف",
                "تُحدد الطلبات المطابقة للصنف، وتُحتسب قيمة كل طلب بالكامل.");
        details.put("البيانات حتى", asOf.toString());
        return details;
    }

    private static String money(BigDecimal value) { return value.setScale(2).toPlainString(); }
    private static String timestamp(Timestamp value) { return value == null ? null : value.toInstant().toString(); }
}

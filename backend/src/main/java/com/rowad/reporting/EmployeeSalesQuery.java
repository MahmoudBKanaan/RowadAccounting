package com.rowad.reporting;

import com.rowad.reporting.ReportPeriodResolver.DateBasis;
import com.rowad.reporting.ReportPeriodResolver.Period;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Created-order attribution stays with the creator, never the payment actor. */
@Service
public class EmployeeSalesQuery {
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private final NamedParameterJdbcTemplate jdbc;
    private final JdbcTemplate clock;

    public EmployeeSalesQuery(NamedParameterJdbcTemplate jdbc, JdbcTemplate clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ,
            propagation = Propagation.REQUIRED)
    public ReportResult read(ReportRegistry.Definition definition, ReportFilter filter,
            Period period) {
        Objects.requireNonNull(definition);
        Objects.requireNonNull(filter);
        Objects.requireNonNull(period);
        if (!definition.key().equals("sales-by-employee")
                || period.family() != ReportType.SALES_BY_EMPLOYEE)
            throw new IllegalArgumentException("Employee sales period required");
        String dateColumn = switch (period.basis()) {
            case CREATION -> "o.created_at";
            case ISSUE -> "i.issued_at";
            default -> throw new IllegalArgumentException("Employee sales date basis required");
        };
        Instant asOf = clock.queryForObject("SELECT transaction_timestamp()",
                Timestamp.class).toInstant();
        MapSqlParameterSource p = new MapSqlParameterSource();
        StringBuilder where = new StringBuilder("WHERE TRUE ");
        if (period.basis() == DateBasis.ISSUE) where.append("AND i.id IS NOT NULL ");
        if (period.startInclusive() != null) {
            where.append("AND ").append(dateColumn).append(" >= :first ");
            p.addValue("first", Timestamp.from(period.startInclusive()));
        }
        if (period.endExclusive() != null) {
            where.append("AND ").append(dateColumn).append(" < :end ");
            p.addValue("end", Timestamp.from(period.endExclusive()));
        }
        String creator = filter.values().get("creatorId");
        if (creator != null) {
            where.append("AND o.created_by=:creatorId ");
            p.addValue("creatorId", UUID.fromString(creator));
        }
        String status = filter.values().get("status");
        if (status != null) {
            where.append("AND o.status=:status ");
            p.addValue("status", status);
        }
        String item = filter.values().get("itemId");
        if (item != null) {
            where.append("AND EXISTS (SELECT 1 FROM order_line l WHERE l.order_id=o.id "
                    + "AND l.catalog_item_id=:itemId) ");
            p.addValue("itemId", UUID.fromString(item));
        }
        String from = " FROM sales_order o JOIN app_user creator ON creator.id=o.created_by "
                + "LEFT JOIN invoice i ON i.id=o.invoice_id "
                + "LEFT JOIN LATERAL (SELECT coalesce(sum(gross_amount),0) AS gross "
                + "FROM order_payment WHERE order_id=o.id) payment ON true ";
        List<EmployeeRow> all = jdbc.query("SELECT o.created_by,creator.display_name,"
                + "count(*) AS order_count,sum(o.gross_total) AS created_value,"
                + "coalesce(sum(o.gross_total) FILTER (WHERE i.id IS NOT NULL),0) AS issued_value,"
                + "coalesce(sum(CASE WHEN o.status='PAID' THEN o.gross_total "
                + "WHEN o.status='PARTIALLY_PAID' THEN payment.gross ELSE 0 END),0) AS paid_value,"
                + "coalesce(sum(CASE WHEN o.status='PENDING_PAYMENT' THEN o.gross_total "
                + "WHEN o.status='PARTIALLY_PAID' THEN o.gross_total-payment.gross "
                + "ELSE 0 END),0) AS pending_value,"
                + "coalesce(sum(o.gross_total) FILTER (WHERE o.status='REFUNDED'),0) AS refunded_value,"
                + "sum(o.discount_amount) AS discount " + from + where
                + "GROUP BY o.created_by,creator.display_name "
                + "ORDER BY creator.display_name,o.created_by", p, (rs, ignored) ->
                new EmployeeRow(rs.getObject("created_by", UUID.class),
                        rs.getString("display_name"), rs.getLong("order_count"),
                        rs.getBigDecimal("created_value"), rs.getBigDecimal("issued_value"),
                        rs.getBigDecimal("paid_value"), rs.getBigDecimal("pending_value"),
                        rs.getBigDecimal("refunded_value"), rs.getBigDecimal("discount")));

        long orderCount = 0;
        BigDecimal createdValue = ZERO, issuedValue = ZERO, paidValue = ZERO;
        BigDecimal pendingValue = ZERO, refundedValue = ZERO, discount = ZERO;
        for (EmployeeRow row : all) {
            orderCount += row.count();
            createdValue = createdValue.add(row.created());
            issuedValue = issuedValue.add(row.issued());
            paidValue = paidValue.add(row.paid());
            pendingValue = pendingValue.add(row.pending());
            refundedValue = refundedValue.add(row.refunded());
            discount = discount.add(row.discount());
        }
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("orderCount", orderCount);
        totals.put("createdValue", money(createdValue));
        totals.put("issuedValue", money(issuedValue));
        totals.put("paidValue", money(paidValue));
        totals.put("pendingValue", money(pendingValue));
        totals.put("refundedValue", money(refundedValue));
        totals.put("discount", money(discount));

        long offset = (long) filter.page() * filter.size();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (long index = offset; index < all.size()
                && index < offset + filter.size(); index++) {
            EmployeeRow row = all.get((int) index);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("creatorId", row.id().toString());
            result.put("creator", row.name());
            result.put("orderCount", row.count());
            result.put("createdValue", money(row.created()));
            result.put("issuedValue", money(row.issued()));
            result.put("paidValue", money(row.paid()));
            result.put("pendingValue", money(row.pending()));
            result.put("refundedValue", money(row.refunded()));
            result.put("discount", money(row.discount()));
            rows.add(result);
        }
        Map<String, String> description = new LinkedHashMap<>(
                OrderRegisterQuery.description(definition, filter, asOf));
        description.put("إسناد الموظف", "إلى منشئ الطلب، وليس منفذ تأكيد السداد أو الاسترداد.");
        description.put("نطاق القياس", period.basis() == DateBasis.CREATION
                ? "طلبات أُنشئت في الفترة؛ حالة السداد والإصدار حالية لهذه المجموعة."
                : "طلبات صدرت فواتيرها في الفترة؛ حالة السداد الحالية لهذه المجموعة.");
        return new ReportResult(definition.key(), definition.label(), definition.columns(),
                definition.summaries(), rows, totals, description, filter.dateBasis(),
                definition.dateBases().get(filter.dateBasis()), filter.page(), filter.size(),
                all.size());
    }

    private record EmployeeRow(UUID id, String name, long count, BigDecimal created,
            BigDecimal issued, BigDecimal paid, BigDecimal pending, BigDecimal refunded,
            BigDecimal discount) {}

    private static String money(BigDecimal amount) {
        return amount.setScale(2).toPlainString();
    }
}

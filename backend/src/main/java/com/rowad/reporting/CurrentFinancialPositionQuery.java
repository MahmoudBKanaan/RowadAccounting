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

/** Current saved-order state with refund events displayed separately. */
@Service
public class CurrentFinancialPositionQuery {
    private final NamedParameterJdbcTemplate jdbc;
    private final JdbcTemplate clock;

    public CurrentFinancialPositionQuery(NamedParameterJdbcTemplate jdbc, JdbcTemplate clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ,
            propagation = Propagation.REQUIRED)
    public ReportResult read(ReportRegistry.Definition definition, ReportFilter filter, Period period) {
        Objects.requireNonNull(definition);
        if (!definition.key().equals("current-financial-position"))
            throw new IllegalArgumentException("Report type");
        Instant asOf = clock.queryForObject("SELECT transaction_timestamp()", Timestamp.class).toInstant();
        OrderReportPredicate scope = new OrderReportPredicate(period, filter, false);
        State state = jdbc.queryForObject("SELECT "
                + "count(*) FILTER (WHERE o.status='PENDING_PAYMENT') AS pending_count,"
                + "count(*) FILTER (WHERE o.status='PARTIALLY_PAID') AS partial_count,"
                + "count(*) FILTER (WHERE o.status='PAID') AS paid_count,"
                + "count(*) FILTER (WHERE o.status='REFUNDED') AS refunded_count,"
                + "coalesce(sum(o.gross_total) FILTER (WHERE o.status='PENDING_PAYMENT'),0) AS pending,"
                + "coalesce(sum(o.gross_total) FILTER (WHERE o.status='PARTIALLY_PAID'),0) AS partial,"
                + "coalesce(sum(o.gross_total) FILTER (WHERE o.status='PAID'),0) AS paid,"
                + "coalesce(sum(o.gross_total) FILTER (WHERE o.status='REFUNDED'),0) AS refunded,"
                + "coalesce(sum(p.gross) FILTER (WHERE o.status='PARTIALLY_PAID'),0) AS partial_paid "
                + "FROM sales_order o LEFT JOIN LATERAL (SELECT coalesce(sum(gross_amount),0) "
                + "AS gross FROM order_payment WHERE order_id=o.id) p ON true "
                + scope.sql(), scope.parameters(),
                (rs, index) -> new State(rs.getLong("pending_count"),
                        rs.getLong("partial_count"), rs.getLong("paid_count"),
                        rs.getLong("refunded_count"), rs.getBigDecimal("pending"),
                        rs.getBigDecimal("partial"), rs.getBigDecimal("paid"),
                        rs.getBigDecimal("refunded"), rs.getBigDecimal("partial_paid")));
        BigDecimal recorded = jdbc.queryForObject("SELECT coalesce(sum(r.gross_amount),0) "
                + "FROM order_refund r JOIN sales_order o ON o.id=r.order_id " + scope.sql(),
                scope.parameters(), BigDecimal.class);
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("orderCount", state.pendingCount() + state.partialCount()
                + state.paidCount() + state.refundedCount());
        totals.put("pendingBalance", money(state.pending().add(
                state.partial().subtract(state.partialPaid()))));
        totals.put("currentlyPaid", money(state.paid().add(state.partialPaid())));
        totals.put("recordedRefunds", money(recorded));
        totals.put("nonRefundedOrderValue", money(state.pending().add(state.partial())
                .add(state.paid())));
        totals.put("refundedOrderValue", money(state.refunded()));
        List<Map<String, Object>> all = List.of(
                row("PENDING_PAYMENT", "بانتظار السداد", state.pendingCount(),
                        state.pending(), BigDecimal.ZERO, state.pending()),
                row("PARTIALLY_PAID", "مدفوع جزئياً", state.partialCount(),
                        state.partial(), state.partialPaid(),
                        state.partial().subtract(state.partialPaid())),
                row("PAID", "مدفوع حالياً", state.paidCount(),
                        state.paid(), state.paid(), BigDecimal.ZERO),
                row("REFUNDED", "مسترد", state.refundedCount(),
                        state.refunded(), BigDecimal.ZERO, BigDecimal.ZERO));
        long offset = (long) filter.page() * filter.size();
        List<Map<String, Object>> page = offset >= all.size() ? List.of()
                : all.subList((int) offset, (int) Math.min(all.size(), offset + filter.size()));
        Map<String, String> description = new LinkedHashMap<>(
                OrderRegisterQuery.description(definition, filter, asOf));
        description.put("نوع القياس", "القيم الحالية للطلبات؛ ليست مقبوضات نقدية أو أرباحاً.");
        return new ReportResult(definition.key(), definition.label(), definition.columns(),
                definition.summaries(), page, totals, description,
                filter.dateBasis(), definition.dateBases().get(filter.dateBasis()),
                filter.page(), filter.size(), all.size());
    }

    private record State(long pendingCount, long partialCount, long paidCount,
            long refundedCount, BigDecimal pending, BigDecimal partial,
            BigDecimal paid, BigDecimal refunded, BigDecimal partialPaid) {}

    private static Map<String, Object> row(String status, String label, long count,
            BigDecimal gross, BigDecimal currentlyPaid, BigDecimal pendingBalance) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("status", status);
        row.put("label", label);
        row.put("orderCount", count);
        row.put("gross", money(gross));
        row.put("currentlyPaid", money(currentlyPaid));
        row.put("pendingBalance", money(pendingBalance));
        return row;
    }

    private static String money(BigDecimal value) { return value.setScale(2).toPlainString(); }
}

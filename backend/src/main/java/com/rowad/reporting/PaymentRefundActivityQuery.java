package com.rowad.reporting;

import com.rowad.reporting.ReportPeriodResolver.DateBasis;
import com.rowad.reporting.ReportPeriodResolver.Period;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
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

/** Immutable financial events by their own occurrence times and confirming actors. */
@Service
public class PaymentRefundActivityQuery {
    private static final String EVENTS = " FROM ("
            + "SELECT p.id,p.order_id,p.confirmed_by AS actor_id,p.paid_at AS occurred_at,"
            + "p.gross_amount,'PAYMENT'::text AS event_type FROM order_payment p "
            + "UNION ALL SELECT r.id,r.order_id,r.confirmed_by AS actor_id,"
            + "r.refunded_at AS occurred_at,r.gross_amount,'REFUND'::text AS event_type "
            + "FROM order_refund r) e "
            + "JOIN sales_order o ON o.id=e.order_id "
            + "JOIN app_user actor ON actor.id=e.actor_id ";
    private final NamedParameterJdbcTemplate jdbc;
    private final JdbcTemplate clock;

    public PaymentRefundActivityQuery(NamedParameterJdbcTemplate jdbc, JdbcTemplate clock) {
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
        if (!definition.key().equals("payment-refund-activity")
                || period.family() != ReportType.PAYMENT_REFUND_ACTIVITY
                || period.basis() != DateBasis.EVENT)
            throw new IllegalArgumentException("Payment/refund event period required");
        Instant asOf = clock.queryForObject("SELECT transaction_timestamp()",
                Timestamp.class).toInstant();
        MapSqlParameterSource p = new MapSqlParameterSource();
        StringBuilder where = new StringBuilder("WHERE TRUE ");
        if (period.startInclusive() != null) {
            where.append("AND e.occurred_at >= :first ");
            p.addValue("first", Timestamp.from(period.startInclusive()));
        }
        if (period.endExclusive() != null) {
            where.append("AND e.occurred_at < :end ");
            p.addValue("end", Timestamp.from(period.endExclusive()));
        }
        String actor = filter.values().get("actorId");
        if (actor != null) {
            where.append("AND e.actor_id=:actorId ");
            p.addValue("actorId", UUID.fromString(actor));
        }
        String order = filter.values().get("orderId");
        if (order != null) {
            where.append("AND e.order_id=:orderId ");
            p.addValue("orderId", UUID.fromString(order));
        }
        String eventType = filter.values().get("eventType");
        if (eventType != null) {
            where.append("AND e.event_type=:eventType ");
            p.addValue("eventType", eventType);
        }

        Summary summary = jdbc.queryForObject("SELECT count(*) AS event_count,"
                + "coalesce(sum(e.gross_amount) FILTER (WHERE e.event_type='PAYMENT'),0) "
                + "AS collections,coalesce(sum(e.gross_amount) "
                + "FILTER (WHERE e.event_type='REFUND'),0) AS refunds "
                + EVENTS + where, p, (rs, ignored) -> new Summary(
                        rs.getLong("event_count"), rs.getBigDecimal("collections"),
                        rs.getBigDecimal("refunds")));
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("grossCollections", money(summary.collections()));
        totals.put("refundOutflow", money(summary.refunds()));
        totals.put("netCollections", money(summary.collections().subtract(summary.refunds())));
        p.addValue("limit", filter.size());
        p.addValue("offset", (long) filter.page() * filter.size());
        List<Map<String, Object>> rows = jdbc.query("SELECT e.id,e.order_id,o.number_value,"
                + "e.event_type,e.actor_id,actor.display_name AS actor_name,"
                + "e.occurred_at,e.gross_amount " + EVENTS + where
                + "ORDER BY e.occurred_at DESC,e.event_type,e.id "
                + "LIMIT :limit OFFSET :offset", p, (rs, ignored) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    String type = rs.getString("event_type");
                    BigDecimal gross = rs.getBigDecimal("gross_amount");
                    row.put("id", rs.getObject("id", UUID.class).toString());
                    row.put("orderId", rs.getObject("order_id", UUID.class).toString());
                    row.put("orderNumber", String.format(java.util.Locale.ROOT, "%08d",
                            rs.getLong("number_value")));
                    row.put("eventType", type);
                    row.put("actorId", rs.getObject("actor_id", UUID.class).toString());
                    row.put("actor", rs.getString("actor_name"));
                    row.put("occurredAt", rs.getTimestamp("occurred_at").toInstant().toString());
                    row.put("gross", money(gross));
                    row.put("signedGross", money(type.equals("REFUND") ? gross.negate() : gross));
                    return row;
                });
        Map<String, String> description = new LinkedHashMap<>(
                OrderRegisterQuery.description(definition, filter, asOf));
        description.put("المنفذ", "من أكد السداد أو الاسترداد؛ وليس منشئ الطلب.");
        description.put("طريقة الحساب", "السداد بتاريخ استلامه الفعلي والاسترداد بتاريخ تنفيذه الفعلي.");
        return new ReportResult(definition.key(), definition.label(), definition.columns(),
                definition.summaries(), rows, totals, description, filter.dateBasis(),
                definition.dateBases().get(filter.dateBasis()), filter.page(), filter.size(),
                summary.count());
    }

    private record Summary(long count, BigDecimal collections, BigDecimal refunds) {}

    private static String money(BigDecimal amount) {
        return amount.setScale(2).toPlainString();
    }
}

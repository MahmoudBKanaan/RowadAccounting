package com.rowad.payments;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Internal financial read model. No report route is exposed while report access is unresolved. */
@Repository
public class FinancialEventQuery {
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private final JdbcTemplate jdbc;

    public FinancialEventQuery(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public enum EventType { PAYMENT, REFUND }

    public record Event(EventType type, UUID id, UUID orderId, UUID actorId,
            Instant occurredAt, BigDecimal netAmount, BigDecimal vatAmount,
            BigDecimal grossAmount) {
        public BigDecimal signedGrossAmount() {
            return type == EventType.REFUND ? grossAmount.negate() : grossAmount;
        }
    }

    public record CurrentPosition(BigDecimal pendingBalance, BigDecimal currentlyPaid,
            BigDecimal refundedOrderValue, BigDecimal nonRefundedOrderValue,
            BigDecimal recordedRefunds) {}

    public record PeriodActivity(List<Event> events, BigDecimal grossCollections,
            BigDecimal refundOutflow, BigDecimal netCollections) {
        public PeriodActivity { events = List.copyOf(events); }
    }

    /** Current state and all-time refund events are read from one database snapshot. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CurrentPosition currentPosition() {
        BigDecimal[] state = jdbc.queryForObject("SELECT "
                + "COALESCE(sum(CASE WHEN o.status='PENDING_PAYMENT' THEN o.gross_total "
                + "WHEN o.status='PARTIALLY_PAID' THEN o.gross_total-p.gross "
                + "ELSE 0 END),0), "
                + "COALESCE(sum(CASE WHEN o.status='PAID' THEN o.gross_total "
                + "WHEN o.status='PARTIALLY_PAID' THEN p.gross ELSE 0 END),0), "
                + "COALESCE(sum(o.gross_total) FILTER (WHERE o.status='REFUNDED'),0) "
                + "FROM sales_order o LEFT JOIN LATERAL (SELECT COALESCE(sum(gross_amount),0) "
                + "AS gross FROM order_payment WHERE order_id=o.id) p ON true",
                (rs, ignored) -> new BigDecimal[] {
                    rs.getBigDecimal(1).setScale(2), rs.getBigDecimal(2).setScale(2),
                    rs.getBigDecimal(3).setScale(2)
                });
        BigDecimal refunds = jdbc.queryForObject("SELECT COALESCE(sum(gross_amount),0) "
                + "FROM order_refund", BigDecimal.class).setScale(2);
        return new CurrentPosition(state[0], state[1], state[2],
                state[0].add(state[1]), refunds);
    }

    /** Half-open UTC interval; each event uses its own immutable event timestamp. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PeriodActivity period(Instant startInclusive, Instant endExclusive) {
        Objects.requireNonNull(startInclusive);
        Objects.requireNonNull(endExclusive);
        if (!startInclusive.isBefore(endExclusive)) {
            throw new IllegalArgumentException("Period end must follow start");
        }
        List<Event> events = jdbc.query("SELECT event_type,id,order_id,confirmed_by,"
                + "occurred_at,net_amount,vat_amount,gross_amount FROM ("
                + "SELECT 'PAYMENT' AS event_type,id,order_id,confirmed_by,paid_at AS occurred_at,"
                + "net_amount,vat_amount,gross_amount FROM order_payment "
                + "WHERE paid_at >= ? AND paid_at < ? UNION ALL "
                + "SELECT 'REFUND' AS event_type,id,order_id,confirmed_by,"
                + "refunded_at AS occurred_at,net_amount,vat_amount,gross_amount "
                + "FROM order_refund WHERE refunded_at >= ? AND refunded_at < ?"
                + ") activity ORDER BY occurred_at,event_type,id",
                (rs, ignored) -> new Event(EventType.valueOf(rs.getString("event_type")),
                        rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class),
                        rs.getObject("confirmed_by", UUID.class),
                        rs.getTimestamp("occurred_at").toInstant(),
                        rs.getBigDecimal("net_amount"), rs.getBigDecimal("vat_amount"),
                        rs.getBigDecimal("gross_amount")),
                Timestamp.from(startInclusive), Timestamp.from(endExclusive),
                Timestamp.from(startInclusive), Timestamp.from(endExclusive));
        BigDecimal collections = ZERO;
        BigDecimal outflow = ZERO;
        for (Event event : events) {
            if (event.type() == EventType.PAYMENT) collections = collections.add(event.grossAmount());
            else outflow = outflow.add(event.grossAmount());
        }
        return new PeriodActivity(events, collections, outflow,
                collections.subtract(outflow));
    }
}

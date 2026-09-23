package com.rowad.reporting;

import com.rowad.reporting.ReportPeriodResolver.Period;
import com.rowad.reporting.ReportQueryRepository.OrderRow;
import com.rowad.reporting.ReportQueryRepository.ProductRow;
import com.rowad.reporting.ReportQueryRepository.TaskRow;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Internal read models; the delegated report grant is enforced at the HTTP boundary. */
@Service
public class ReportReadService {
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private final JdbcTemplate jdbc;
    private final ReportQueryRepository queries;

    public ReportReadService(JdbcTemplate jdbc, ReportQueryRepository queries) {
        this.jdbc = jdbc;
        this.queries = queries;
    }

    public record MoneyTotals(BigDecimal net, BigDecimal vat,
            BigDecimal discount, BigDecimal gross) {}

    public record ReadSnapshot<T>(Period period, Instant asOf, List<T> rows,
            MoneyTotals totals) {
        public ReadSnapshot { rows = List.copyOf(rows); }
    }

    public record TaskResult(Period period, Instant asOf, List<TaskRow> rows,
            long distinctTaskCount) {
        public TaskResult { rows = List.copyOf(rows); }
    }

    /** Item match selects whole orders, including all their saved line money. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ,
            propagation = Propagation.REQUIRES_NEW)
    public ReadSnapshot<OrderRow> orderRegister(Period period, UUID itemId,
            UUID creatorId, String status) {
        Instant asOf = asOf();
        List<OrderRow> rows = queries.orders(period, itemId, creatorId, status);
        return new ReadSnapshot<>(period, asOf, rows, totals(rows.stream()
                .map(row -> new MoneyTotals(row.netAmount(), row.vatAmount(),
                        row.discountAmount(), row.grossAmount())).toList()));
    }

    /** Item/category filters aggregate only matching historical line snapshots. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ,
            propagation = Propagation.REQUIRES_NEW)
    public ReadSnapshot<ProductRow> products(Period period, UUID itemId,
            UUID categoryId, UUID creatorId, String status) {
        Instant asOf = asOf();
        List<ProductRow> rows = queries.products(period, itemId, categoryId,
                creatorId, status);
        return new ReadSnapshot<>(period, asOf, rows, totals(rows.stream()
                .map(row -> new MoneyTotals(row.netAmount(), row.vatAmount(),
                        row.discountAmount(), row.grossAmount())).toList()));
    }

    /** Option matches select each task once, even when it has many options. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ,
            propagation = Propagation.REQUIRES_NEW)
    public TaskResult taskOverview(Period period, String status, UUID creatorId,
            UUID technicianId, String optionCode) {
        Instant asOf = asOf();
        List<TaskRow> rows = queries.tasks(period, status, creatorId,
                technicianId, optionCode);
        return new TaskResult(period, asOf, rows, rows.size());
    }

    private Instant asOf() {
        return jdbc.queryForObject("SELECT transaction_timestamp()", Timestamp.class).toInstant();
    }

    private static MoneyTotals totals(List<MoneyTotals> rows) {
        BigDecimal net = ZERO, vat = ZERO, discount = ZERO, gross = ZERO;
        for (MoneyTotals row : rows) {
            net = net.add(row.net());
            vat = vat.add(row.vat());
            discount = discount.add(row.discount());
            gross = gross.add(row.gross());
        }
        return new MoneyTotals(net, vat, discount, gross);
    }
}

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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Operational issued-document values and separately scoped payment/refund allocations. */
@Service
public class InternalVatQuery {
    private final NamedParameterJdbcTemplate jdbc;
    private final JdbcTemplate clock;

    public InternalVatQuery(NamedParameterJdbcTemplate jdbc, JdbcTemplate clock) {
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
        if (!definition.key().equals("internal-vat")
                || period.family() != ReportType.INTERNAL_VAT_SUMMARY
                || (period.basis() != DateBasis.ISSUE && period.basis() != DateBasis.EVENT))
            throw new IllegalArgumentException("Internal VAT date basis required");
        Instant asOf = clock.queryForObject("SELECT transaction_timestamp()",
                Timestamp.class).toInstant();
        MapSqlParameterSource p = new MapSqlParameterSource();
        if (period.startInclusive() != null)
            p.addValue("first", Timestamp.from(period.startInclusive()));
        if (period.endExclusive() != null)
            p.addValue("end", Timestamp.from(period.endExclusive()));

        String issueBounds = bounds("i.issued_at", period);
        String paymentBounds = bounds("p.paid_at", period);
        String refundBounds = bounds("r.refunded_at", period);
        String cohort = period.basis() == DateBasis.ISSUE
                ? "i.issued_at IS NOT NULL " + issueBounds
                : "(EXISTS (SELECT 1 FROM order_payment p WHERE p.order_id=o.id "
                    + paymentBounds + ") OR EXISTS (SELECT 1 FROM order_refund r "
                    + "WHERE r.order_id=o.id " + refundBounds + "))";
        String scoped = " WITH scoped AS (SELECT o.id,o.status,o.net_amount,o.vat_amount,"
                + "o.gross_total,i.id IS NOT NULL AS has_invoice "
                + "FROM sales_order o LEFT JOIN invoice i ON i.order_id=o.id "
                + "WHERE " + cohort + ") ";
        Amount issued = jdbc.queryForObject(scoped + "SELECT count(*) AS record_count,"
                + "coalesce(sum(net_amount),0) AS net,coalesce(sum(vat_amount),0) AS vat,"
                + "coalesce(sum(gross_total),0) AS gross FROM scoped WHERE has_invoice",
                p, this::amount);
        Amount current = jdbc.queryForObject(scoped + "SELECT count(*) AS record_count,"
                + "coalesce(sum(net_amount),0) AS net,coalesce(sum(vat_amount),0) AS vat,"
                + "coalesce(sum(gross_total),0) AS gross FROM scoped "
                + "WHERE has_invoice AND status <> 'REFUNDED'", p, this::amount);
        String eventScope = period.basis() == DateBasis.EVENT
                ? bounds("e.occurred_at", period) : "";
        String events = scoped + "SELECT e.kind,count(*) AS record_count,"
                + "coalesce(sum(e.net_amount),0) AS net,coalesce(sum(e.vat_amount),0) AS vat,"
                + "coalesce(sum(e.gross_amount),0) AS gross FROM ("
                + "SELECT 'PAYMENT'::text AS kind,p.order_id,p.paid_at AS occurred_at,"
                + "p.net_amount,p.vat_amount,p.gross_amount FROM order_payment p "
                + "UNION ALL SELECT 'REFUND'::text,r.order_id,r.refunded_at,"
                + "r.net_amount,r.vat_amount,r.gross_amount FROM order_refund r) e "
                + "JOIN scoped s ON s.id=e.order_id WHERE TRUE " + eventScope + "GROUP BY e.kind";
        Map<String, Amount> byKind = new LinkedHashMap<>();
        jdbc.query(events, p, (java.sql.ResultSet rs) -> {
            while (rs.next()) byKind.put(rs.getString("kind"), amount(rs, 0));
            return null;
        });
        Amount paid = byKind.getOrDefault("PAYMENT", Amount.ZERO);
        Amount refunded = byKind.getOrDefault("REFUND", Amount.ZERO);

        Map<String, Object> totals = new LinkedHashMap<>();
        put(totals, "issued", issued);
        put(totals, "paid", paid);
        put(totals, "refunded", refunded);
        put(totals, "currentIssued", current);
        List<Map<String, Object>> all = List.of(
                row("ORIGINAL_ISSUED", "الفواتير المصدرة أصلاً", issued),
                row("PAYMENT", "تخصيص السداد المسجل", paid),
                row("REFUND", "تخصيص الاسترداد المسجل", refunded),
                row("CURRENT_NON_REFUNDED", "الفواتير المصدرة غير المستردة حالياً", current));
        long offset = (long) filter.page() * filter.size();
        List<Map<String, Object>> rows = offset >= all.size() ? List.of()
                : new ArrayList<>(all.subList((int) offset,
                        (int) Math.min(all.size(), offset + filter.size())));
        Map<String, String> description = new LinkedHashMap<>(
                OrderRegisterQuery.description(definition, filter, asOf));
        description.put("تصنيف التقرير", "بيانات تشغيلية داخلية؛ ليست إقراراً ضريبياً نظامياً.");
        description.put("نطاق الفواتير", period.basis() == DateBasis.ISSUE
                ? "الفواتير التي صدرت خلال الفترة؛ تبقى قيمها الأصلية بعد الاسترداد."
                : "القيم الأصلية للفواتير التي حدث لها سداد أو استرداد خلال الفترة، "
                    + "ولو صدرت خارج الفترة؛ تُحسب الفاتورة مرة واحدة. "
                    + "الدفعات الجزئية دون فاتورة لا تدخل قيمة الفواتير.");
        description.put("نطاق التخصيص", period.basis() == DateBasis.ISSUE
                ? "السداد والاسترداد المسجلان لهذه الفواتير حتى وقت القراءة، "
                    + "بصرف النظر عن تاريخ الحركة."
                : "كل دفعة، بما فيها الجزئية قبل إصدار الفاتورة، والاسترداد بتاريخ "
                    + "حدوثهما الفعلي خلال الفترة فقط.");
        description.put("القيمة الحالية", "قيمة الفواتير المختارة التي لم تُسترد حالياً؛ "
                + "لا يُطرح الاسترداد منها مرة ثانية.");
        return new ReportResult(definition.key(), definition.label(), definition.columns(),
                definition.summaries(), rows, totals, description, filter.dateBasis(),
                definition.dateBases().get(filter.dateBasis()), filter.page(), filter.size(),
                all.size());
    }

    private Amount amount(java.sql.ResultSet rs, int ignored) throws java.sql.SQLException {
        return new Amount(rs.getLong("record_count"), rs.getBigDecimal("net"),
                rs.getBigDecimal("vat"), rs.getBigDecimal("gross"));
    }

    private static String bounds(String column, Period period) {
        return (period.startInclusive() == null ? "" : "AND " + column + " >= :first ")
                + (period.endExclusive() == null ? "" : "AND " + column + " < :end ");
    }

    private static void put(Map<String, Object> totals, String prefix, Amount value) {
        totals.put(prefix + "Count", value.count());
        totals.put(prefix + "Net", money(value.net()));
        totals.put(prefix + "Vat", money(value.vat()));
        totals.put(prefix + "Gross", money(value.gross()));
    }

    private static Map<String, Object> row(String source, String label, Amount amount) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("source", source);
        row.put("label", label);
        row.put("count", amount.count());
        row.put("net", money(amount.net()));
        row.put("vat", money(amount.vat()));
        row.put("gross", money(amount.gross()));
        return row;
    }

    private record Amount(long count, BigDecimal net, BigDecimal vat, BigDecimal gross) {
        private static final Amount ZERO = new Amount(0, BigDecimal.ZERO,
                BigDecimal.ZERO, BigDecimal.ZERO);
    }

    private static String money(BigDecimal amount) {
        return amount.setScale(2).toPlainString();
    }
}

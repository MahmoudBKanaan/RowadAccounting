package com.rowad.reporting;

import com.rowad.reporting.ReportPeriodResolver.DateBasis;
import com.rowad.reporting.ReportPeriodResolver.Period;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** One row per order/task or pre-aggregated snapshot line group; no multiplying joins. */
@Repository
public class ReportQueryRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public ReportQueryRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record OrderRow(UUID id, long numberValue, UUID creatorId, String status,
            Instant createdAt, Instant issuedAt, BigDecimal netAmount,
            BigDecimal vatAmount, BigDecimal discountAmount, BigDecimal grossAmount) {}

    public record ProductRow(UUID itemId, UUID categoryId, String categoryNameAr,
            String itemNameAr, String unit, String kind, BigDecimal quantity,
            BigDecimal netAmount, BigDecimal vatAmount, BigDecimal discountAmount,
            BigDecimal grossAmount) {}

    public record TaskRow(UUID id, String status, UUID creatorId,
            UUID technicianId, Instant createdAt, Instant startedAt, Instant endedAt) {}

    public List<OrderRow> orders(Period period, UUID itemId, UUID creatorId,
            String status) {
        if (period.family() != ReportType.ORDER_REGISTER)
            throw new IllegalArgumentException("Order register period required");
        MapSqlParameterSource p = bounds(period);
        StringBuilder sql = new StringBuilder("SELECT o.id,o.number_value,o.created_by,o.status,"
                + "o.created_at,i.issued_at,o.net_amount,o.vat_amount,"
                + "o.discount_amount,o.gross_total FROM sales_order o "
                + "LEFT JOIN invoice i ON i.id=o.invoice_id "
                + "WHERE TRUE ");
        period(sql, period, "o.created_at");
        optional(sql, p, creatorId, "creator", "o.created_by");
        optional(sql, p, status, "status", "o.status");
        if (itemId != null) {
            sql.append("AND EXISTS (SELECT 1 FROM order_line l "
                    + "WHERE l.order_id=o.id AND l.catalog_item_id=:item) ");
            p.addValue("item", itemId);
        }
        sql.append("ORDER BY o.created_at,o.id");
        return jdbc.query(sql.toString(), p, (rs, ignored) ->
                new OrderRow(rs.getObject("id", UUID.class), rs.getLong("number_value"),
                        rs.getObject("created_by", UUID.class), rs.getString("status"),
                        rs.getTimestamp("created_at").toInstant(),
                        instant(rs.getTimestamp("issued_at")), rs.getBigDecimal("net_amount"),
                        rs.getBigDecimal("vat_amount"), rs.getBigDecimal("discount_amount"),
                        rs.getBigDecimal("gross_total")));
    }

    /** Group by historical identities and labels, never by mutable live catalog rows. */
    public List<ProductRow> products(Period period, UUID itemId, UUID categoryId,
            UUID creatorId, String status) {
        if (period.family() != ReportType.PRODUCTS_AND_SERVICES)
            throw new IllegalArgumentException("Product report period required");
        String dateColumn = switch (period.basis()) {
            case CREATION -> "o.created_at";
            case ISSUE -> "i.issued_at";
            default -> throw new IllegalArgumentException("Product date basis required");
        };
        MapSqlParameterSource p = bounds(period);
        StringBuilder sql = new StringBuilder("SELECT l.catalog_item_id,l.category_id,"
                + "l.category_name_snapshot,l.name_snapshot,l.unit_snapshot,"
                + "l.kind_snapshot,sum(l.quantity) AS quantity,"
                + "sum(l.net_amount) AS net_amount,sum(l.vat_amount) AS vat_amount,"
                + "sum(l.discount_amount) AS discount_amount,"
                + "sum(l.gross_after_discount) AS gross_amount "
                + "FROM order_line l JOIN sales_order o ON o.id=l.order_id "
                + "LEFT JOIN invoice i ON i.id=o.invoice_id WHERE TRUE ");
        if (period.basis() == ReportPeriodResolver.DateBasis.ISSUE)
            sql.append("AND i.issued_at IS NOT NULL ");
        period(sql, period, dateColumn);
        optional(sql, p, itemId, "item", "l.catalog_item_id");
        optional(sql, p, categoryId, "category", "l.category_id");
        optional(sql, p, creatorId, "creator", "o.created_by");
        optional(sql, p, status, "status", "o.status");
        sql.append("GROUP BY l.catalog_item_id,l.category_id,l.category_name_snapshot,"
                + "l.name_snapshot,l.unit_snapshot,l.kind_snapshot "
                + "ORDER BY l.category_name_snapshot,l.name_snapshot,l.catalog_item_id,"
                + "l.unit_snapshot,l.kind_snapshot,l.category_id");
        return jdbc.query(sql.toString(), p, (rs, ignored) -> new ProductRow(
                        rs.getObject("catalog_item_id", UUID.class),
                        rs.getObject("category_id", UUID.class),
                        rs.getString("category_name_snapshot"),
                        rs.getString("name_snapshot"), rs.getString("unit_snapshot"),
                        rs.getString("kind_snapshot"), rs.getBigDecimal("quantity"),
                        rs.getBigDecimal("net_amount"), rs.getBigDecimal("vat_amount"),
                        rs.getBigDecimal("discount_amount"), rs.getBigDecimal("gross_amount")));
    }

    public List<TaskRow> tasks(Period period, String status, UUID creatorId,
            UUID technicianId, String optionCode) {
        if (period.family() != ReportType.TASK_OVERVIEW)
            throw new IllegalArgumentException("Task overview period required");
        String dateColumn = switch (period.basis()) {
            case CREATION -> "t.created_at";
            case TASK_START -> "t.started_at";
            case TASK_END -> "t.ended_at";
            default -> throw new IllegalArgumentException("Task date basis required");
        };
        MapSqlParameterSource p = bounds(period);
        StringBuilder sql = new StringBuilder("SELECT t.id,t.status,t.created_by,t.assigned_technician_id,"
                + "t.created_at,t.started_at,t.ended_at FROM production_task t WHERE TRUE ");
        period(sql, period, dateColumn);
        optional(sql, p, status, "status", "t.status");
        optional(sql, p, creatorId, "creator", "t.created_by");
        optional(sql, p, technicianId, "technician", "t.assigned_technician_id");
        if (optionCode != null) {
            sql.append("AND EXISTS (SELECT 1 FROM task_application_option a "
                    + "WHERE a.task_id=t.id AND a.option_code=:option) ");
            p.addValue("option", optionCode);
        }
        sql.append("ORDER BY ").append(dateColumn).append(",t.id");
        return jdbc.query(sql.toString(), p, (rs, ignored) -> new TaskRow(
                        rs.getObject("id", UUID.class), rs.getString("status"),
                        rs.getObject("created_by", UUID.class),
                        rs.getObject("assigned_technician_id", UUID.class),
                        rs.getTimestamp("created_at").toInstant(),
                        instant(rs.getTimestamp("started_at")),
                        instant(rs.getTimestamp("ended_at"))));
    }

    private static MapSqlParameterSource bounds(Period period) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        if (period.startInclusive() != null)
            params.addValue("first", Timestamp.from(period.startInclusive()));
        if (period.endExclusive() != null)
            params.addValue("end", Timestamp.from(period.endExclusive()));
        return params;
    }

    private static void period(StringBuilder sql, Period period, String column) {
        if (period.startInclusive() != null)
            sql.append("AND ").append(column).append(" >= :first ");
        if (period.endExclusive() != null)
            sql.append("AND ").append(column).append(" < :end ");
    }

    private static void optional(StringBuilder sql, MapSqlParameterSource params,
            Object value, String parameter, String column) {
        if (value != null) {
            sql.append("AND ").append(column).append("=:").append(parameter).append(' ');
            params.addValue(parameter, value);
        }
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }
}

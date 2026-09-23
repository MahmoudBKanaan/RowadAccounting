package com.rowad.reporting;

import com.rowad.reporting.ReportPeriodResolver.Period;
import java.sql.Timestamp;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

/** Fixed SQL predicates shared by whole-order reports; every client value is bound. */
final class OrderReportPredicate {
    private final StringBuilder sql = new StringBuilder(" WHERE TRUE ");
    private final MapSqlParameterSource parameters = new MapSqlParameterSource();

    OrderReportPredicate(Period period, ReportFilter filter, boolean register) {
        if (period.startInclusive() != null) {
            sql.append("AND o.created_at >= :first ");
            parameters.addValue("first", Timestamp.from(period.startInclusive()));
        }
        if (period.endExclusive() != null) {
            sql.append("AND o.created_at < :end ");
            parameters.addValue("end", Timestamp.from(period.endExclusive()));
        }
        equal("creatorId", "o.created_by", filter);
        item(filter.values().get("itemId"));
        if (register) {
            equal("status", "o.status", filter);
            equal("customerPhone", "o.customer_phone", filter);
            String number = filter.values().get("number");
            if (number != null) {
                sql.append("AND o.number_value = :number ");
                parameters.addValue("number", Long.parseLong(number));
            }
            String customer = filter.values().get("customer");
            if (customer != null) {
                sql.append("AND o.customer_name ILIKE :customer ESCAPE '!' ");
                parameters.addValue("customer", "%" + customer.replace("!", "!!")
                        .replace("%", "!%").replace("_", "!_") + "%");
            }
            String issued = filter.values().get("issueState");
            if (issued != null) sql.append(issued.equals("ISSUED")
                    ? "AND o.invoice_id IS NOT NULL " : "AND o.invoice_id IS NULL ");
        }
    }

    private void equal(String key, String column, ReportFilter filter) {
        String value = filter.values().get(key);
        if (value == null) return;
        sql.append("AND ").append(column).append(" = :").append(key).append(' ');
        parameters.addValue(key, key.equals("creatorId") ? UUID.fromString(value) : value);
    }

    private void item(String raw) {
        if (raw == null) return;
        sql.append("AND EXISTS (SELECT 1 FROM order_line l WHERE l.order_id=o.id "
                + "AND l.catalog_item_id=:itemId) ");
        parameters.addValue("itemId", UUID.fromString(raw));
    }

    String sql() { return sql.toString(); }
    MapSqlParameterSource parameters() { return parameters; }
}

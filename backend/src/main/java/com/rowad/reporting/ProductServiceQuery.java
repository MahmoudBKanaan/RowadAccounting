package com.rowad.reporting;

import com.rowad.reporting.ReportPeriodResolver.Period;
import com.rowad.reporting.ReportQueryRepository.ProductRow;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Historical line snapshots, with item/category filters applied before aggregation. */
@Service
public class ProductServiceQuery {
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private final ReportQueryRepository queries;
    private final JdbcTemplate clock;

    public ProductServiceQuery(ReportQueryRepository queries, JdbcTemplate clock) {
        this.queries = queries;
        this.clock = clock;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ,
            propagation = Propagation.REQUIRED)
    public ReportResult read(ReportRegistry.Definition definition, ReportFilter filter,
            Period period) {
        Objects.requireNonNull(definition);
        Objects.requireNonNull(filter);
        Objects.requireNonNull(period);
        if (!definition.key().equals("products-services")
                || period.family() != ReportType.PRODUCTS_AND_SERVICES)
            throw new IllegalArgumentException("Product report period required");
        Instant asOf = clock.queryForObject("SELECT transaction_timestamp()",
                Timestamp.class).toInstant();
        List<ProductRow> all = queries.products(period, uuid(filter, "itemId"),
                uuid(filter, "categoryId"), uuid(filter, "creatorId"),
                filter.values().get("status"));
        BigDecimal net = ZERO, vat = ZERO, gross = ZERO, discount = ZERO;
        Map<String, BigDecimal> quantities = new LinkedHashMap<>();
        for (ProductRow row : all) {
            net = net.add(row.netAmount());
            vat = vat.add(row.vatAmount());
            gross = gross.add(row.grossAmount());
            discount = discount.add(row.discountAmount());
            quantities.merge(row.unit(), row.quantity(), BigDecimal::add);
        }
        Map<String, Object> totals = new LinkedHashMap<>();
        Map<String, String> quantityByUnit = new LinkedHashMap<>();
        quantities.forEach((unit, quantity) -> quantityByUnit.put(unit, quantity.toPlainString()));
        totals.put("quantityByUnit", quantityByUnit);
        totals.put("net", money(net));
        totals.put("vat", money(vat));
        totals.put("gross", money(gross));
        totals.put("discount", money(discount));

        long offset = (long) filter.page() * filter.size();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (long index = offset; index < all.size() && index < offset + filter.size(); index++) {
            ProductRow product = all.get((int) index);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("itemId", product.itemId().toString());
            row.put("categoryId", product.categoryId().toString());
            row.put("item", product.itemNameAr());
            row.put("category", product.categoryNameAr());
            row.put("kind", product.kind());
            row.put("unit", product.unit());
            row.put("quantity", product.quantity().toPlainString());
            row.put("net", money(product.netAmount()));
            row.put("vat", money(product.vatAmount()));
            row.put("gross", money(product.grossAmount()));
            row.put("discount", money(product.discountAmount()));
            rows.add(row);
        }
        Map<String, String> description = new LinkedHashMap<>(
                OrderRegisterQuery.description(definition, filter, asOf));
        description.remove("احتساب الصنف");
        description.put("نطاق الحساب", "تُجمع البنود المطابقة فقط من لقطات الطلبات المحفوظة؛ "
                + "الكمية مجمعة لكل وحدة على حدة. حالة الطلب حالية.");
        return new ReportResult(definition.key(), definition.label(), definition.columns(),
                definition.summaries(), rows, totals, description, filter.dateBasis(),
                definition.dateBases().get(filter.dateBasis()), filter.page(), filter.size(),
                all.size());
    }

    private static UUID uuid(ReportFilter filter, String key) {
        String raw = filter.values().get(key);
        return raw == null ? null : UUID.fromString(raw);
    }

    private static String money(BigDecimal value) {
        return value.setScale(2).toPlainString();
    }
}

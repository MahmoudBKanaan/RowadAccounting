package com.rowad.orders.pricing;

import com.rowad.operations.BusinessRuleException;
import com.rowad.orders.OrderLineConfiguration;
import com.rowad.orders.PricingMode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Authoritative workbook-option and measurement pricing for configured lines. */
@Service
public class ConfiguredOrderPricing {
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal MAX_UNIT = new BigDecimal("1000000.00");
    private static final BigDecimal MAX_TOTAL = new BigDecimal("100000000.00");
    private final JdbcTemplate jdbc;
    private final TaxCalculator tax = new TaxCalculator();

    public ConfiguredOrderPricing(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private record Option(UUID id, String label, String rule, BigDecimal value,
            String groupKey) {}

    public record Selection(UUID catalogItemId, String unit, BigDecimal basePrice,
            BigDecimal submittedQuantity, OrderLineConfiguration configuration) {}

    public PricedOrder price(List<Selection> selections) {
        return price(selections, 0);
    }

    public PricedOrder price(List<Selection> selections, int generalDiscountPercent) {
        if (!List.of(0, 5, 10).contains(generalDiscountPercent))
            throw invalid("PRICING_DISCOUNT_INVALID", "الخصم العام المسموح ٠ أو ٥ أو ١٠٪.");
        if (selections == null || selections.isEmpty() || selections.size() > 100)
            throw invalid("PRICING_LINE_COUNT", "أضف بنداً واحداً إلى مئة بند.");
        List<PricedLine> lines = new ArrayList<>(selections.size());
        BigDecimal before = money(0), discountTotal = money(0), netTotal = money(0);
        BigDecimal vatTotal = money(0), grossTotal = money(0);
        for (int index = 0; index < selections.size(); index++) {
            Selection source = selections.get(index);
            OrderLineConfiguration config = source.configuration();
            if (config == null || source.catalogItemId() == null)
                throw invalid("LINE_CONFIGURATION_REQUIRED", "أكمل مواصفات كل بند.");
            int count = config.itemCount() == null ? 0 : config.itemCount();
            if (count < 1 || count > 100000)
                throw invalid("ITEM_COUNT_INVALID", "عدد القطع أو النسخ يجب أن يكون بين ١ و١٠٠٬٠٠٠.");
            BigDecimal length = dimension(config.lengthCm() == null
                    ? null : config.lengthCm().value());
            BigDecimal width = dimension(config.widthCm() == null
                    ? null : config.widthCm().value());
            BigDecimal quantity;
            switch (source.unit()) {
                case "المتر الطولي" -> {
                    if (length == null || width != null) throw invalid("DIMENSIONS_INVALID", "أدخل الطول فقط لهذا الصنف.");
                    quantity = length.multiply(BigDecimal.valueOf(count))
                            .divide(HUNDRED, 3, RoundingMode.HALF_UP);
                }
                case "المتر المربع" -> {
                    if (length == null || width == null) throw invalid("DIMENSIONS_INVALID", "أدخل الطول والعرض لهذا الصنف.");
                    quantity = length.multiply(width).multiply(BigDecimal.valueOf(count))
                            .divide(new BigDecimal("10000"), 3, RoundingMode.HALF_UP);
                }
                default -> {
                    if (length != null || width != null) throw invalid("DIMENSIONS_INVALID",
                            "هذا الصنف يحسب بالعدد دون أبعاد.");
                    quantity = BigDecimal.valueOf(count).setScale(3);
                }
            }
            if (quantity.signum() <= 0 || quantity.compareTo(new BigDecimal("100000.000")) > 0
                    || source.submittedQuantity() == null || quantity.compareTo(source.submittedQuantity()) != 0)
                throw invalid("QUANTITY_MISMATCH", "الكمية لا تطابق الأبعاد والعدد المدخلين.");
            int discountPercent = config.discountPercent() == null ? 0 : config.discountPercent();
            if (!List.of(0, 5, 10).contains(discountPercent))
                throw invalid("LINE_DISCOUNT_INVALID", "خصم البند المسموح ٠ أو ٥ أو ١٠٪.");
            boolean manual = config.manualUnitGross() != null;
            if (manual && discountPercent != 0)
                throw invalid("MANUAL_DISCOUNT_INVALID", "السعر اليدوي لا يجتمع مع الخصم.");
            BigDecimal unit = source.basePrice();
            BigDecimal itemAddon = money(0);
            Set<UUID> selected = new HashSet<>(config.selectedOptionIds());
            if (selected.size() != config.selectedOptionIds().size() || selected.size() > 3)
                throw invalid("OPTION_INVALID", "تكررت مواصفة أو تجاوز عدد المواصفات المتاح.");
            List<Option> available = jdbc.query("SELECT id,label_ar,price_rule,price_value,group_key "
                    + "FROM catalog_option WHERE catalog_item_id=? ORDER BY position",
                    (row, ignored) -> new Option(row.getObject(1, UUID.class), row.getString(2),
                            row.getString(3), row.getBigDecimal(4), row.getString(5)),
                    source.catalogItemId());
            List<Option> chosen = available.stream().filter(option -> selected.contains(option.id())).toList();
            if (chosen.size() != selected.size())
                throw invalid("OPTION_INVALID", "مواصفة غير متاحة لهذا الصنف. حدّث الكتالوج.");
            Set<String> groups = new HashSet<>();
            for (Option option : chosen) {
                if (option.groupKey() != null && !groups.add(option.groupKey()))
                    throw invalid("OPTION_GROUP_INVALID", "اختر مقاساً واحداً فقط للصنف.");
                if (option.rule().equals("UNIT_REPLACE")) unit = option.value();
            }
            for (Option option : chosen) {
                if (option.rule().equals("PERCENT")) unit = unit.multiply(
                        BigDecimal.ONE.add(option.value().divide(HUNDRED)))
                        .setScale(2, RoundingMode.HALF_UP);
            }
            for (Option option : chosen) {
                if (option.rule().equals("UNIT_ADD")) unit = unit.add(option.value());
                if (option.rule().equals("ITEM_ADD")) itemAddon = itemAddon.add(option.value());
            }
            if (manual) { unit = config.manualUnitGross().value(); itemAddon = money(0); }
            if (unit.signum() <= 0 || unit.scale() > 2 || unit.compareTo(MAX_UNIT) > 0)
                throw invalid("PRICING_UNIT_INVALID", "سعر الوحدة خارج النطاق المسموح.");
            BigDecimal fixedAddon = itemAddon.multiply(BigDecimal.valueOf(count)).setScale(2);
            BigDecimal gross = unit.multiply(quantity).add(fixedAddon)
                    .setScale(2, RoundingMode.HALF_UP);
            if (gross.signum() <= 0 || gross.compareTo(MAX_TOTAL) > 0)
                throw invalid("PRICING_LINE_INVALID", "قيمة البند خارج النطاق المسموح.");
            int effectiveDiscountPercent = Math.max(discountPercent, generalDiscountPercent);
            BigDecimal discount = gross.multiply(BigDecimal.valueOf(effectiveDiscountPercent))
                    .divide(HUNDRED, 2, RoundingMode.HALF_UP);
            BigDecimal finalGross = gross.subtract(discount);
            TaxCalculator.TaxSplit split = tax.fromInclusive(finalGross);
            lines.add(new PricedLine(index + 1, source.catalogItemId(), source.basePrice(),
                    unit.setScale(2), quantity, 15, gross, discount, split.net(), split.vat(),
                    finalGross, count, length, width, fixedAddon, discountPercent, manual,
                    String.join(",", chosen.stream().map(option -> option.id().toString()).toList()),
                    String.join(" • ", chosen.stream().map(Option::label).toList())));
            before = before.add(gross);
            discountTotal = discountTotal.add(discount);
            netTotal = netTotal.add(split.net());
            vatTotal = vatTotal.add(split.vat());
            grossTotal = grossTotal.add(finalGross);
        }
        if (grossTotal.compareTo(MAX_TOTAL) > 0)
            throw invalid("PRICING_TOTAL_LIMIT", "إجمالي الطلب يتجاوز الحد المسموح.");
        return new PricedOrder(PricingMode.CATALOG, generalDiscountPercent, lines, before, discountTotal,
                netTotal, vatTotal, grossTotal);
    }

    private static BigDecimal dimension(BigDecimal value) {
        if (value == null) return null;
        if (value.signum() <= 0 || value.scale() > 3
                || value.compareTo(new BigDecimal("100000.000")) > 0)
            throw invalid("DIMENSIONS_INVALID", "أدخل الأبعاد بالسنتيمتر، حتى ثلاث منازل عشرية.");
        return value.setScale(3);
    }

    private static BigDecimal money(long value) { return BigDecimal.valueOf(value).setScale(2); }
    private static BusinessRuleException invalid(String code, String message) {
        return BusinessRuleException.invalidInput(code, message);
    }
}

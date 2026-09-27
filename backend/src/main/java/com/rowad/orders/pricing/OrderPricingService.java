package com.rowad.orders.pricing;

import com.rowad.orders.PricingMode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/** No database, clock, HTTP or floating-point dependency. Input catalog values are caller-verified. */
public final class OrderPricingService {
    private static final BigDecimal UNIT_MAX = new BigDecimal("1000000.00");
    private static final BigDecimal QUANTITY_MAX = new BigDecimal("100000.000");
    private static final BigDecimal TOTAL_MAX = new BigDecimal("100000000.00");
    private static final BigDecimal ZERO_MONEY = new BigDecimal("0.00");
    private final DiscountAllocator discounts = new DiscountAllocator();
    private final TaxCalculator tax = new TaxCalculator();

    public PricedOrder price(PricingInput input) {
        if (input == null || input.mode() == null) throw invalid("PRICING_MODE_INVALID",
                "اختر طريقة التسعير قبل حساب الطلب.");
        if (input.mode() == PricingMode.MANUAL && input.discountPercent() != 0
                || input.mode() == PricingMode.CATALOG &&
                !List.of(0, 5, 10).contains(input.discountPercent())) {
            throw invalid("PRICING_DISCOUNT_INVALID",
                    "الخصم المسموح هو ٠ أو ٥ أو ١٠٪ في التسعير الأساسي، وصفر في التسعير اليدوي.");
        }
        if (input.lines() == null || input.lines().isEmpty() || input.lines().size() > 100) {
            throw invalid("PRICING_LINE_COUNT", "يجب أن يحتوي الطلب على بند واحد إلى ١٠٠ بند.");
        }

        List<PreparedLine> prepared = new ArrayList<>(input.lines().size());
        BigDecimal before = ZERO_MONEY;
        for (int index = 0; index < input.lines().size(); index++) {
            PricingInput.Line line = input.lines().get(index);
            if (line == null || line.catalogItemId() == null) {
                throw invalid("PRICING_CATALOG_REFERENCE_REQUIRED",
                        "كل بند يحتاج مرجع منتج أو خدمة من الكتالوج.");
            }
            BigDecimal catalogPrice = unit(line.catalogUnitGross());
            BigDecimal applied;
            if (input.mode() == PricingMode.MANUAL) {
                applied = unit(line.manualUnitGross());
            } else {
                if (line.manualUnitGross() != null) throw invalid("PRICING_MODE_INVALID",
                        "لا يُقبل سعر يدوي في وضع سعر الكتالوج.");
                applied = catalogPrice;
            }
            BigDecimal quantity = quantity(line.quantity());
            BigDecimal gross = tax.lineGross(applied, quantity);
            if (gross.signum() == 0) throw invalid("PRICING_LINE_ZERO",
                    "قيمة بند الطلب بعد التقريب صفر؛ عدّل السعر أو الكمية.");
            prepared.add(new PreparedLine(index + 1, line.catalogItemId(), catalogPrice,
                    applied, quantity, gross));
            before = before.add(gross);
        }

        DiscountAllocator.Allocation allocation = discounts.allocate(
                prepared.stream().map(PreparedLine::gross).toList(), input.discountPercent());
        BigDecimal discount = allocation.total();
        List<PricedLine> lines = new ArrayList<>(prepared.size());
        BigDecimal netTotal = ZERO_MONEY;
        BigDecimal vatTotal = ZERO_MONEY;
        BigDecimal grossTotal = ZERO_MONEY;
        BigDecimal discountTotal = ZERO_MONEY;
        for (int index = 0; index < prepared.size(); index++) {
            PreparedLine source = prepared.get(index);
            BigDecimal allocated = allocation.lines().get(index);
            BigDecimal finalGross = source.gross().subtract(allocated);
            if (finalGross.signum() <= 0) throw invalid("PRICING_LINE_ZERO",
                    "لا يمكن أن يصبح بند الطلب صفراً بعد توزيع الخصم.");
            TaxCalculator.TaxSplit taxSplit = tax.fromInclusive(finalGross);
            BigDecimal net = taxSplit.net();
            BigDecimal vat = taxSplit.vat();
            lines.add(new PricedLine(source.position(), source.catalogItemId(),
                    source.catalogPrice(), source.appliedPrice(), source.quantity(), 15,
                    source.gross(), allocated, net, vat, finalGross,
                    1, null, null, ZERO_MONEY, 0,
                    input.mode() == PricingMode.MANUAL, "", ""));
            discountTotal = discountTotal.add(allocated);
            netTotal = netTotal.add(net);
            vatTotal = vatTotal.add(vat);
            grossTotal = grossTotal.add(finalGross);
        }
        if (grossTotal.signum() <= 0 || grossTotal.compareTo(TOTAL_MAX) > 0) {
            throw invalid("PRICING_TOTAL_LIMIT",
                    "إجمالي الطلب يجب أن يكون أكبر من صفر ولا يتجاوز ١٠٠٬٠٠٠٬٠٠٠ ر.س.");
        }
        if (discountTotal.compareTo(discount) != 0
                || grossTotal.compareTo(before.subtract(discount)) != 0
                || grossTotal.compareTo(netTotal.add(vatTotal)) != 0) {
            throw new IllegalStateException("Pricing totals did not reconcile");
        }
        return new PricedOrder(input.mode(), input.discountPercent(), lines,
                before, discount, netTotal, vatTotal, grossTotal);
    }

    private static BigDecimal unit(BigDecimal value) {
        if (value == null || value.scale() > 2 || value.signum() <= 0
                || value.compareTo(UNIT_MAX) > 0) {
            throw invalid("PRICING_UNIT_INVALID",
                    "سعر الوحدة يجب أن يكون موجباً وبحد أقصى ١٬٠٠٠٬٠٠٠ ر.س وخانتين عشريتين.");
        }
        return value.setScale(2);
    }

    private static BigDecimal quantity(BigDecimal value) {
        if (value == null || value.scale() > 3 || value.signum() <= 0
                || value.compareTo(QUANTITY_MAX) > 0) {
            throw invalid("PRICING_QUANTITY_INVALID",
                    "الكمية يجب أن تكون موجبة وبحد أقصى ١٠٠٬٠٠٠ وثلاث خانات عشرية.");
        }
        return value.setScale(3);
    }

    private static PricingException invalid(String code, String message) {
        return new PricingException(code, message);
    }

    private record PreparedLine(int position, java.util.UUID catalogItemId,
            BigDecimal catalogPrice, BigDecimal appliedPrice, BigDecimal quantity,
            BigDecimal gross) {}
}

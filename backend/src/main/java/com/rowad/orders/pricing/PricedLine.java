package com.rowad.orders.pricing;

import java.math.BigDecimal;
import java.util.UUID;

/** All monetary outputs are exact two-decimal SAR values. */
public record PricedLine(int position, UUID catalogItemId, BigDecimal catalogUnitGross,
        BigDecimal appliedUnitGross, BigDecimal quantity, int vatRatePercent,
        BigDecimal grossBeforeDiscount, BigDecimal discountAmount,
        BigDecimal netAmount, BigDecimal vatAmount, BigDecimal grossAfterDiscount,
        int itemCount, BigDecimal lengthCm, BigDecimal widthCm,
        BigDecimal fixedAddonGross, int lineDiscountPercent, boolean manualPriceUsed,
        String selectedOptionIds, String selectedOptionLabels) {
    public PricedLine(int position, UUID catalogItemId, BigDecimal catalogUnitGross,
            BigDecimal appliedUnitGross, BigDecimal quantity, int vatRatePercent,
            BigDecimal grossBeforeDiscount, BigDecimal discountAmount,
            BigDecimal netAmount, BigDecimal vatAmount, BigDecimal grossAfterDiscount) {
        this(position, catalogItemId, catalogUnitGross, appliedUnitGross, quantity,
                vatRatePercent, grossBeforeDiscount, discountAmount, netAmount,
                vatAmount, grossAfterDiscount, 1, null, null, BigDecimal.ZERO,
                0, false, "", "");
    }
}

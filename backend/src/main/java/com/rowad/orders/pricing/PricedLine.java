package com.rowad.orders.pricing;

import java.math.BigDecimal;
import java.util.UUID;

/** All monetary outputs are exact two-decimal SAR values. */
public record PricedLine(int position, UUID catalogItemId, BigDecimal catalogUnitGross,
        BigDecimal appliedUnitGross, BigDecimal quantity, int vatRatePercent,
        BigDecimal grossBeforeDiscount, BigDecimal discountAmount,
        BigDecimal netAmount, BigDecimal vatAmount, BigDecimal grossAfterDiscount) {}

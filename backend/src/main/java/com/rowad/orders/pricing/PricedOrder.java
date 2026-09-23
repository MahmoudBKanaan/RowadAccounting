package com.rowad.orders.pricing;

import com.rowad.orders.PricingMode;
import java.math.BigDecimal;
import java.util.List;

/** Order totals are sums of the returned lines, never independently re-rounded. */
public record PricedOrder(PricingMode mode, int discountPercent, List<PricedLine> lines,
        BigDecimal totalBeforeDiscount, BigDecimal discountAmount,
        BigDecimal netAmount, BigDecimal vatAmount, BigDecimal grossTotal) {
    public PricedOrder { lines = List.copyOf(lines); }
}

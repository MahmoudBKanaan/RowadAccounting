package com.rowad.orders.pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** VAT is extracted from each final inclusive line gross, never from order gross. */
public final class TaxCalculator {
    private static final BigDecimal VAT_DIVISOR = new BigDecimal("1.15");

    public record TaxSplit(BigDecimal net, BigDecimal vat) {}

    public BigDecimal lineGross(BigDecimal unitGross, BigDecimal quantity) {
        if (unitGross == null || quantity == null
                || unitGross.signum() <= 0 || quantity.signum() <= 0) {
            throw new IllegalArgumentException("Positive unit price and quantity required");
        }
        return unitGross.multiply(quantity).setScale(2, RoundingMode.HALF_UP);
    }

    public TaxSplit fromInclusive(BigDecimal finalGross) {
        if (finalGross == null || finalGross.scale() != 2 || finalGross.signum() <= 0) {
            throw new IllegalArgumentException("Positive inclusive gross cents required");
        }
        BigDecimal net = finalGross.divide(VAT_DIVISOR, 2, RoundingMode.HALF_UP);
        return new TaxSplit(net, finalGross.subtract(net));
    }
}

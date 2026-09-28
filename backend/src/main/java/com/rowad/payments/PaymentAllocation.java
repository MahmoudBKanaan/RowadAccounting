package com.rowad.payments;

import com.rowad.shared.api.MoneyAmount;
import java.math.BigDecimal;
import java.math.RoundingMode;

/** Allocates each received amount against the order's fixed net/VAT totals. */
final class PaymentAllocation {
    record Split(MoneyAmount net, MoneyAmount vat, MoneyAmount gross) {}

    private PaymentAllocation() {}

    static Split allocate(MoneyAmount orderNet, MoneyAmount orderVat,
            MoneyAmount alreadyPaidNet, MoneyAmount alreadyPaidGross,
            MoneyAmount received) {
        BigDecimal orderGross = orderNet.value().add(orderVat.value());
        BigDecimal newPaidGross = alreadyPaidGross.value().add(received.value());
        if (received.value().signum() <= 0 || newPaidGross.compareTo(orderGross) > 0) {
            throw new IllegalArgumentException("Payment must be positive and within the balance");
        }
        // Round cumulative net, then take the delta. The last installment
        // therefore receives every remaining cent without accumulating drift.
        BigDecimal cumulativeNet = newPaidGross.compareTo(orderGross) == 0
                ? orderNet.value()
                : newPaidGross.multiply(orderNet.value()).divide(orderGross, 2, RoundingMode.HALF_UP);
        BigDecimal net = cumulativeNet.subtract(alreadyPaidNet.value());
        BigDecimal vat = received.value().subtract(net);
        if (net.signum() < 0 || vat.signum() < 0) {
            throw new IllegalArgumentException("Existing payment allocation is inconsistent");
        }
        return new Split(new MoneyAmount(net), new MoneyAmount(vat), received);
    }
}

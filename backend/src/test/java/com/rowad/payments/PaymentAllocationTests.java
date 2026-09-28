package com.rowad.payments;

import com.rowad.shared.api.MoneyAmount;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PaymentAllocationTests {
    private static MoneyAmount sar(String value) { return new MoneyAmount(new BigDecimal(value)); }

    @Test void installmentSplitsReconcileExactlyToTheSavedOrder() {
        var first = PaymentAllocation.allocate(sar("100.00"), sar("15.00"),
                sar("0.00"), sar("0.00"), sar("30.00"));
        var second = PaymentAllocation.allocate(sar("100.00"), sar("15.00"),
                first.net(), first.gross(), sar("85.00"));
        assertEquals(sar("26.09"), first.net());
        assertEquals(sar("3.91"), first.vat());
        assertEquals(sar("73.91"), second.net());
        assertEquals(sar("11.09"), second.vat());
        assertEquals(sar("100.00"), sar(first.net().value().add(second.net().value()).toPlainString()));
        assertEquals(sar("15.00"), sar(first.vat().value().add(second.vat().value()).toPlainString()));
    }

    @Test void finalSmallInstallmentConsumesTheRemainingCents() {
        var last = PaymentAllocation.allocate(sar("100.00"), sar("15.00"),
                sar("99.99"), sar("114.99"), sar("0.01"));
        assertEquals(sar("0.01"), last.net());
        assertEquals(sar("0.00"), last.vat());
    }

    @Test void rejectsZeroAndOverpayment() {
        assertThrows(IllegalArgumentException.class, () -> PaymentAllocation.allocate(
                sar("100.00"), sar("15.00"), sar("0.00"), sar("0.00"), sar("0.00")));
        assertThrows(IllegalArgumentException.class, () -> PaymentAllocation.allocate(
                sar("100.00"), sar("15.00"), sar("26.09"), sar("30.00"), sar("85.01")));
    }
}

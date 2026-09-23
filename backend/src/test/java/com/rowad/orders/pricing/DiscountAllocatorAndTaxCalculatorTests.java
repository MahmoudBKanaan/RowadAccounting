package com.rowad.orders.pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DiscountAllocatorAndTaxCalculatorTests {
    private final DiscountAllocator allocator = new DiscountAllocator();
    private final TaxCalculator tax = new TaxCalculator();

    @Test
    void halfUpLineGrossAndInclusiveVatUseOnlyTheRoundedLine() {
        assertEquals(money("0.01"), tax.lineGross(money("0.05"), money("0.100")));
        assertEquals(money("0.01"), tax.lineGross(money("0.01"), money("0.500")));
        assertEquals(money("0.00"), tax.lineGross(money("0.01"), money("0.001")));
        var split = tax.fromInclusive(money("207.00"));
        assertEquals(money("180.00"), split.net());
        assertEquals(money("27.00"), split.vat());
        assertEquals(money("207.00"), split.net().add(split.vat()));
        assertThrows(IllegalArgumentException.class, () -> tax.fromInclusive(money("0.00")));
    }

    @Test
    void exactRemaindersAndPositionsAllocateEveryCent() {
        var tied = allocator.allocate(List.of(money("0.05"), money("0.05"),
                money("0.05")), 10);
        assertEquals(money("0.02"), tied.total());
        assertEquals(List.of(money("0.01"), money("0.01"), money("0.00")),
                tied.lines());
        var weighted = allocator.allocate(List.of(money("0.02"), money("0.03"),
                money("0.04")), 20);
        assertEquals(money("0.02"), weighted.total());
        assertEquals(List.of(money("0.00"), money("0.01"), money("0.01")),
                weighted.lines());
        assertThrows(UnsupportedOperationException.class,
                () -> tied.lines().add(money("0.01")));
    }

    @Test
    void manyFractionalLinesReconcileAgainstIndependentExactRationalShares() {
        List<BigDecimal> gross = new ArrayList<>();
        for (int index = 0; index < 100; index++) {
            gross.add(tax.lineGross(index % 2 == 0 ? money("17.25") : money("0.07"),
                    index % 3 == 0 ? money("1.333") : money("2.001")));
        }
        BigDecimal before = gross.stream().reduce(money("0.00"), BigDecimal::add);
        for (int rate : List.of(0, 5, 10, 20)) {
            var result = allocator.allocate(gross, rate);
            BigDecimal expectedDiscount = before.multiply(BigDecimal.valueOf(rate))
                    .divide(money("100"), 2, RoundingMode.HALF_UP);
            assertEquals(expectedDiscount, result.total());
            assertEquals(expectedDiscount,
                    result.lines().stream().reduce(money("0.00"), BigDecimal::add));
            BigDecimal net = money("0.00");
            BigDecimal vat = money("0.00");
            for (int index = 0; index < gross.size(); index++) {
                BigDecimal finalGross = gross.get(index).subtract(result.lines().get(index));
                assertTrue(finalGross.signum() > 0);
                var split = tax.fromInclusive(finalGross);
                assertEquals(finalGross, split.net().add(split.vat()));
                net = net.add(split.net());
                vat = vat.add(split.vat());
            }
            assertEquals(before.subtract(expectedDiscount), net.add(vat));
        }
    }

    private static BigDecimal money(String value) { return new BigDecimal(value); }
}

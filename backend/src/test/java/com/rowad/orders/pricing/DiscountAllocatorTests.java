package com.rowad.orders.pricing;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DiscountAllocatorTests {
    private final DiscountAllocator allocator = new DiscountAllocator();

    @Test
    void eachAllowedRateReturnsExactWholeDiscountAndUnchangedTwoDecimalStrings() {
        List<BigDecimal> lines = List.of(money("115.00"));
        List<Integer> rates = List.of(0, 5, 10, 20);
        List<String> expected = List.of("0.00", "5.75", "11.50", "23.00");
        for (int index = 0; index < rates.size(); index++) {
            var result = allocator.allocate(lines, rates.get(index));
            assertEquals(expected.get(index), result.total().toPlainString());
            assertEquals(expected.get(index), result.lines().getFirst().toPlainString());
            assertEquals(result, allocator.allocate(lines, rates.get(index)));
        }
    }

    @Test
    void invalidGrossesAndUnsupportedDiscountsAreRejectedBeforeAllocation() {
        for (BigDecimal gross : List.of(money("0.00"), money("-0.01"),
                money("1.001"))) {
            assertThrows(IllegalArgumentException.class,
                    () -> allocator.allocate(List.of(gross), 10));
        }
        for (int rate : List.of(-1, 7, 25)) {
            assertThrows(IllegalArgumentException.class,
                    () -> allocator.allocate(List.of(money("1.00")), rate));
        }
        assertThrows(IllegalArgumentException.class,
                () -> allocator.allocate(List.of(), 0));
    }

    private static BigDecimal money(String value) { return new BigDecimal(value); }
}

package com.rowad.orders.pricing;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Exact-cent proportional allocation; list order is the one-based line position. */
public final class DiscountAllocator {
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal ZERO_MONEY = new BigDecimal("0.00");
    private static final BigInteger ONE_CENT = BigInteger.ONE;

    public record Allocation(BigDecimal total, List<BigDecimal> lines) {
        public Allocation { lines = List.copyOf(lines); }
    }

    public Allocation allocate(List<BigDecimal> lineGrosses, int discountPercent) {
        if (lineGrosses == null || lineGrosses.isEmpty()
                || !List.of(0, 5, 10, 20).contains(discountPercent)) {
            throw new IllegalArgumentException("Invalid discount allocation input");
        }
        BigDecimal before = ZERO_MONEY;
        for (BigDecimal line : lineGrosses) {
            if (line == null || line.scale() != 2 || line.signum() <= 0) {
                throw new IllegalArgumentException("Line gross must be positive cents");
            }
            before = before.add(line);
        }
        BigDecimal discount = before.multiply(BigDecimal.valueOf(discountPercent))
                .divide(HUNDRED, 2, RoundingMode.HALF_UP);
        BigInteger sumCents = before.movePointRight(2).toBigIntegerExact();
        BigInteger discountCents = discount.movePointRight(2).toBigIntegerExact();
        BigInteger[] shares = new BigInteger[lineGrosses.size()];
        BigInteger[] remainders = new BigInteger[lineGrosses.size()];
        BigInteger allocated = BigInteger.ZERO;
        for (int i = 0; i < lineGrosses.size(); i++) {
            BigInteger lineCents = lineGrosses.get(i).movePointRight(2).toBigIntegerExact();
            BigInteger[] divided = lineCents.multiply(discountCents)
                    .divideAndRemainder(sumCents);
            shares[i] = divided[0];
            remainders[i] = divided[1];
            allocated = allocated.add(divided[0]);
        }
        int remaining = discountCents.subtract(allocated).intValueExact();
        if (remaining < 0 || remaining >= lineGrosses.size()) {
            throw new IllegalStateException("Invalid discount allocation remainder");
        }
        List<Integer> positions = new ArrayList<>(lineGrosses.size());
        for (int i = 0; i < lineGrosses.size(); i++) positions.add(i);
        positions.sort(Comparator.<Integer, BigInteger>comparing(i -> remainders[i])
                .reversed().thenComparingInt(i -> i));
        for (int i = 0; i < remaining; i++) {
            shares[positions.get(i)] = shares[positions.get(i)].add(ONE_CENT);
        }
        List<BigDecimal> amounts = new ArrayList<>(shares.length);
        BigDecimal check = ZERO_MONEY;
        for (BigInteger share : shares) {
            BigDecimal amount = new BigDecimal(share, 2);
            amounts.add(amount);
            check = check.add(amount);
        }
        if (check.compareTo(discount) != 0) {
            throw new IllegalStateException("Allocated discount does not reconcile");
        }
        return new Allocation(discount, amounts);
    }
}

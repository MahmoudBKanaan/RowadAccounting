package com.rowad.orders.pricing;

import com.rowad.orders.PricingMode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import static org.junit.jupiter.api.Assertions.*;

class OrderPricingServiceTests {
    private final OrderPricingService calculator = new OrderPricingService();

    @Test
    void kbWorkedCatalogAndManualExamplesAreExact() {
        PricedOrder catalog = calculator.price(new PricingInput(PricingMode.CATALOG, 10,
                List.of(line("115.00", null, "2"))));
        assertMoney("230.00", catalog.totalBeforeDiscount());
        assertMoney("23.00", catalog.discountAmount());
        assertMoney("180.00", catalog.netAmount());
        assertMoney("27.00", catalog.vatAmount());
        assertMoney("207.00", catalog.grossTotal());
        assertEquals(1, catalog.lines().getFirst().position());
        assertEquals(15, catalog.lines().getFirst().vatRatePercent());

        PricedOrder manual = calculator.price(new PricingInput(PricingMode.MANUAL, 0,
                List.of(line("115.00", "80.00", "1"))));
        assertMoney("115.00", manual.lines().getFirst().catalogUnitGross());
        assertMoney("80.00", manual.lines().getFirst().appliedUnitGross());
        assertMoney("69.57", manual.netAmount());
        assertMoney("10.43", manual.vatAmount());
        assertMoney("80.00", manual.grossTotal());
        PricedOrder twentyPercent = calculator.price(new PricingInput(PricingMode.CATALOG, 20,
                List.of(line("115.00", null, "1"))));
        assertMoney("92.00", twentyPercent.grossTotal());
        assertMoney("80.00", twentyPercent.netAmount());
        assertMoney("12.00", twentyPercent.vatAmount());
        assertMoney("109.25", calculator.price(new PricingInput(PricingMode.CATALOG, 5,
                List.of(line("115.00", null, "1")))).grossTotal());
        assertMoney("0.01", calculator.price(new PricingInput(PricingMode.CATALOG, 0,
                List.of(line("0.05", null, "0.100")))).grossTotal());
    }

    @Test
    void centAllocationUsesLargestExactRemainderAndPositionTieBreak() {
        PricedOrder priced = calculator.price(new PricingInput(PricingMode.CATALOG, 10,
                List.of(line("0.05", null, "1"), line("0.05", null, "1"),
                        line("0.05", null, "1"))));
        assertMoney("0.15", priced.totalBeforeDiscount());
        assertMoney("0.02", priced.discountAmount());
        assertMoney("0.01", priced.lines().get(0).discountAmount());
        assertMoney("0.01", priced.lines().get(1).discountAmount());
        assertMoney("0.00", priced.lines().get(2).discountAmount());
        assertMoney("0.13", priced.grossTotal());
        reconcile(priced);

        PricedOrder unequal = calculator.price(new PricingInput(PricingMode.CATALOG, 20,
                List.of(line("0.02", null, "1"), line("0.03", null, "1"),
                        line("0.04", null, "1"))));
        assertMoney("0.00", unequal.lines().get(0).discountAmount());
        assertMoney("0.01", unequal.lines().get(1).discountAmount());
        assertMoney("0.01", unequal.lines().get(2).discountAmount());
        reconcile(unequal);
    }

    @Test
    void vatComesFromEachDiscountedLineRatherThanOrderWideRounding() {
        PricedOrder priced = calculator.price(new PricingInput(PricingMode.CATALOG, 0,
                List.of(line("0.05", null, "1"), line("0.05", null, "1"),
                        line("0.05", null, "1"))));
        assertMoney("0.12", priced.netAmount());
        assertMoney("0.03", priced.vatAmount());
        assertMoney("0.15", priced.grossTotal());
        reconcile(priced);
    }

    @Test
    void hundredLinesWithFractionalQuantitiesAlwaysReconcile() {
        List<PricingInput.Line> lines = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            lines.add(line(i % 2 == 0 ? "17.25" : "0.07", null,
                    i % 3 == 0 ? "1.333" : "2.001"));
        }
        PricedOrder priced = calculator.price(new PricingInput(PricingMode.CATALOG, 20, lines));
        assertEquals(100, priced.lines().size());
        for (int i = 0; i < 100; i++) {
            assertEquals(i + 1, priced.lines().get(i).position());
            assertEquals(3, priced.lines().get(i).quantity().scale());
        }
        reconcile(priced);
        assertThrows(UnsupportedOperationException.class,
                () -> priced.lines().add(priced.lines().getFirst()));
    }

    @Test
    void everyAllowedRateAndRepeatedCalculationReturnIdenticalDecimalStrings() {
        PricingInput input = new PricingInput(PricingMode.CATALOG, 10,
                List.of(line("17.25", null, "1.333"), line("0.07", null, "2.001"),
                        line("115.00", null, "1.000")));
        String expected = moneySignature(calculator.price(input));
        for (int attempt = 0; attempt < 50; attempt++) {
            assertEquals(expected, moneySignature(calculator.price(input)));
        }
        for (int rate : List.of(0, 5, 10, 20)) {
            PricingInput atRate = new PricingInput(PricingMode.CATALOG, rate, input.lines());
            PricedOrder priced = calculator.price(atRate);
            assertEquals(rate, priced.discountPercent());
            reconcile(priced);
            assertEquals(moneySignature(priced), moneySignature(calculator.price(atRate)));
        }
        PricingInput manual = new PricingInput(PricingMode.MANUAL, 0,
                List.of(line("115.00", "80.00", "1.000")));
        assertEquals(moneySignature(calculator.price(manual)),
                moneySignature(calculator.price(manual)));
        assertEquals("230.00|23.00|180.00|27.00|207.00|230.00|23.00|180.00|27.00|207.00",
                moneySignature(calculator.price(new PricingInput(PricingMode.CATALOG, 10,
                        List.of(line("115.00", null, "2.000"))))));
    }

    @Test
    void rejectsInvalidModesDiscountsReferencesAndLineCounts() {
        assertCode("PRICING_MODE_INVALID", () -> calculator.price(
                new PricingInput(null, 0, List.of(line("1.00", null, "1")))));
        for (int discount : List.of(-1, 7, 25)) {
            assertCode("PRICING_DISCOUNT_INVALID", () -> calculator.price(
                    new PricingInput(PricingMode.CATALOG, discount,
                            List.of(line("1.00", null, "1")))));
        }
        assertCode("PRICING_DISCOUNT_INVALID", () -> calculator.price(
                new PricingInput(PricingMode.MANUAL, 5,
                        List.of(line("1.00", "1.00", "1")))));
        assertCode("PRICING_DISCOUNT_INVALID", () -> calculator.price(
                new PricingInput(PricingMode.MANUAL, 20,
                        List.of(line("1.00", "1.00", "1")))));
        assertCode("PRICING_MODE_INVALID", () -> calculator.price(
                new PricingInput(PricingMode.CATALOG, 0,
                        List.of(line("1.00", "2.00", "1")))));
        assertCode("PRICING_UNIT_INVALID", () -> calculator.price(
                new PricingInput(PricingMode.MANUAL, 0,
                        List.of(line("1.00", null, "1")))));
        assertCode("PRICING_CATALOG_REFERENCE_REQUIRED", () -> calculator.price(
                new PricingInput(PricingMode.CATALOG, 0,
                        List.of(new PricingInput.Line(null, money("1.00"), null, money("1"))))));
        assertCode("PRICING_LINE_COUNT", () -> calculator.price(
                new PricingInput(PricingMode.CATALOG, 0, List.of())));
        List<PricingInput.Line> tooMany = new ArrayList<>();
        for (int i = 0; i < 101; i++) tooMany.add(line("1.00", null, "1"));
        assertCode("PRICING_LINE_COUNT", () -> calculator.price(
                new PricingInput(PricingMode.CATALOG, 0, tooMany)));
    }

    @Test
    void rejectsPrecisionLimitsRoundedZeroAndOverflowWithoutCoercion() {
        for (String unit : List.of("0", "-1", "1.001", "1000000.01")) {
            assertCode("PRICING_UNIT_INVALID", () -> calculator.price(
                    new PricingInput(PricingMode.CATALOG, 0,
                            List.of(line(unit, null, "1")))));
        }
        for (String quantity : List.of("0", "-1", "1.0001", "100000.001")) {
            assertCode("PRICING_QUANTITY_INVALID", () -> calculator.price(
                    new PricingInput(PricingMode.CATALOG, 0,
                            List.of(line("1.00", null, quantity)))));
        }
        assertCode("PRICING_UNIT_INVALID", () -> calculator.price(
                new PricingInput(PricingMode.MANUAL, 0,
                        List.of(line("1.00", "2.001", "1")))));
        for (String manual : List.of("0", "-1", "1000000.01")) {
            assertCode("PRICING_UNIT_INVALID", () -> calculator.price(
                    new PricingInput(PricingMode.MANUAL, 0,
                            List.of(line("1.00", manual, "1")))));
        }
        assertCode("PRICING_LINE_ZERO", () -> calculator.price(
                new PricingInput(PricingMode.CATALOG, 0,
                        List.of(line("0.01", null, "0.001")))));
        List<PricingInput.Line> fiveTiny = new ArrayList<>();
        for (int i = 0; i < 5; i++) fiveTiny.add(line("0.01", null, "1"));
        assertCode("PRICING_LINE_ZERO", () -> calculator.price(
                new PricingInput(PricingMode.CATALOG, 20, fiveTiny)));
        assertMoney("100000000.00", calculator.price(new PricingInput(PricingMode.CATALOG,
                0, List.of(line("1000000.00", null, "100")))).grossTotal());
        assertMoney("100000.00", calculator.price(new PricingInput(PricingMode.CATALOG,
                0, List.of(line("1.00", null, "100000.000")))).grossTotal());
        assertCode("PRICING_TOTAL_LIMIT", () -> calculator.price(
                new PricingInput(PricingMode.CATALOG, 0,
                        List.of(line("1000000.00", null, "100.001")))));
        assertCode("PRICING_TOTAL_LIMIT", () -> calculator.price(
                new PricingInput(PricingMode.CATALOG, 0,
                        List.of(line("1000000.00", null, "100"),
                                line("0.01", null, "1")))));
    }

    private static PricingInput.Line line(String catalog, String manual, String quantity) {
        return new PricingInput.Line(UUID.randomUUID(), money(catalog),
                manual == null ? null : money(manual), money(quantity));
    }

    private static BigDecimal money(String value) { return new BigDecimal(value); }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(new BigDecimal(expected), actual);
    }

    private static void assertCode(String code, Executable operation) {
        PricingException failure = assertThrows(PricingException.class, operation);
        assertEquals(code, failure.code());
        assertFalse(failure.getMessage().isBlank());
    }

    private static String moneySignature(PricedOrder priced) {
        List<String> values = new ArrayList<>();
        for (BigDecimal amount : List.of(priced.totalBeforeDiscount(),
                priced.discountAmount(), priced.netAmount(), priced.vatAmount(),
                priced.grossTotal())) values.add(amount.toPlainString());
        for (PricedLine line : priced.lines()) {
            for (BigDecimal amount : List.of(line.grossBeforeDiscount(),
                    line.discountAmount(), line.netAmount(), line.vatAmount(),
                    line.grossAfterDiscount())) values.add(amount.toPlainString());
        }
        return String.join("|", values);
    }

    private static void reconcile(PricedOrder priced) {
        BigDecimal before = new BigDecimal("0.00");
        BigDecimal discount = new BigDecimal("0.00");
        BigDecimal net = new BigDecimal("0.00");
        BigDecimal vat = new BigDecimal("0.00");
        BigDecimal gross = new BigDecimal("0.00");
        for (PricedLine line : priced.lines()) {
            before = before.add(line.grossBeforeDiscount());
            discount = discount.add(line.discountAmount());
            net = net.add(line.netAmount());
            vat = vat.add(line.vatAmount());
            gross = gross.add(line.grossAfterDiscount());
            assertEquals(line.grossBeforeDiscount().subtract(line.discountAmount()),
                    line.grossAfterDiscount());
            assertEquals(line.netAmount().add(line.vatAmount()), line.grossAfterDiscount());
            for (BigDecimal value : List.of(line.grossBeforeDiscount(), line.discountAmount(),
                    line.netAmount(), line.vatAmount(), line.grossAfterDiscount())) {
                assertEquals(2, value.scale());
            }
        }
        assertEquals(before, priced.totalBeforeDiscount());
        assertEquals(discount, priced.discountAmount());
        assertEquals(net, priced.netAmount());
        assertEquals(vat, priced.vatAmount());
        assertEquals(gross, priced.grossTotal());
        assertEquals(before.subtract(discount), gross);
    }
}

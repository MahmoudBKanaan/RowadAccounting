package com.rowad.orders.pricing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

import com.rowad.orders.OrderLineConfiguration;
import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.api.QuantityAmount;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class ConfiguredOrderPricingTests {
    @Test
    void convertsCentimetresToCatalogMetresAndSquareMetres() {
        ConfiguredOrderPricing pricing = new ConfiguredOrderPricing(mock(JdbcTemplate.class));
        var area = new ConfiguredOrderPricing.Selection(UUID.randomUUID(), "المتر المربع",
                new BigDecimal("70.00"), new BigDecimal("12.000"),
                new OrderLineConfiguration(2, new QuantityAmount(new BigDecimal("200.000")),
                        new QuantityAmount(new BigDecimal("300.000")), List.of(), 0, null));
        var linear = new ConfiguredOrderPricing.Selection(UUID.randomUUID(), "المتر الطولي",
                new BigDecimal("50.00"), new BigDecimal("5.000"),
                new OrderLineConfiguration(2, new QuantityAmount(new BigDecimal("250.000")),
                        null, List.of(), 0, null));

        PricedOrder order = pricing.price(List.of(area, linear));

        assertEquals(new BigDecimal("12.000"), order.lines().get(0).quantity());
        assertEquals(new BigDecimal("840.00"), order.lines().get(0).grossAfterDiscount());
        assertEquals(new BigDecimal("5.000"), order.lines().get(1).quantity());
        assertEquals(new BigDecimal("250.00"), order.lines().get(1).grossAfterDiscount());
        assertEquals(new BigDecimal("200.000"), order.lines().get(0).lengthCm());
    }

    @Test
    void usesLargerOfLineAndGeneralDiscountOnceForEveryLine() {
        ConfiguredOrderPricing pricing = new ConfiguredOrderPricing(mock(JdbcTemplate.class));
        var lineDiscount = new ConfiguredOrderPricing.Selection(UUID.randomUUID(), "قطعة",
                new BigDecimal("100.00"), new BigDecimal("1.000"),
                new OrderLineConfiguration(1, null, null, List.of(), 10, null));
        var generalDiscount = new ConfiguredOrderPricing.Selection(UUID.randomUUID(), "خدمة",
                new BigDecimal("100.00"), new BigDecimal("1.000"),
                new OrderLineConfiguration(1, null, null, List.of(), 0, null));
        var manual = new ConfiguredOrderPricing.Selection(UUID.randomUUID(), "خدمة",
                new BigDecimal("50.00"), new BigDecimal("1.000"),
                new OrderLineConfiguration(1, null, null, List.of(), 0,
                        new MoneyAmount(new BigDecimal("80.00"))));

        PricedOrder order = pricing.price(List.of(lineDiscount, generalDiscount, manual), 5);

        assertEquals(5, order.discountPercent());
        assertEquals(new BigDecimal("19.00"), order.discountAmount());
        assertEquals(new BigDecimal("261.00"), order.grossTotal());
        assertEquals(new BigDecimal("90.00"), order.lines().get(0).grossAfterDiscount());
        assertEquals(new BigDecimal("95.00"), order.lines().get(1).grossAfterDiscount());
        assertEquals(new BigDecimal("76.00"), order.lines().get(2).grossAfterDiscount());
        assertEquals(10, order.lines().get(0).lineDiscountPercent());
        assertEquals(0, order.lines().get(1).lineDiscountPercent());

        assertThrows(com.rowad.operations.BusinessRuleException.class,
                () -> pricing.price(List.of(lineDiscount), 20));
    }

    @Test
    void mixesCatalogDiscountAndManualPriceForExistingCountUnits() {
        ConfiguredOrderPricing pricing = new ConfiguredOrderPricing(mock(JdbcTemplate.class));
        var catalog = new ConfiguredOrderPricing.Selection(UUID.randomUUID(), "قطعة",
                new BigDecimal("115.00"), new BigDecimal("2.000"),
                new OrderLineConfiguration(2, null, null, List.of(), 10, null));
        var manual = new ConfiguredOrderPricing.Selection(UUID.randomUUID(), "خدمة",
                new BigDecimal("46.00"), new BigDecimal("1.000"),
                new OrderLineConfiguration(1, null, null, List.of(), 0,
                        new MoneyAmount(new BigDecimal("80.00"))));

        PricedOrder order = pricing.price(List.of(catalog, manual));

        assertEquals(new BigDecimal("287.00"), order.grossTotal());
        assertEquals(new BigDecimal("23.00"), order.discountAmount());
        assertEquals(new BigDecimal("207.00"), order.lines().get(0).grossAfterDiscount());
        assertEquals(new BigDecimal("80.00"), order.lines().get(1).grossAfterDiscount());
        assertTrue(order.lines().get(1).manualPriceUsed());
    }
}

package com.rowad.catalog;

import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.validation.ApiInputException;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CatalogItemRequestTests {
    private static final UUID CATEGORY = UUID.fromString("00000000-0000-4000-8000-000000000001");

    @Test
    void keepsExactDecimalTextForCatalogPrices() {
        var input = new CatalogItemRequest("خدمة", CATEGORY, "SERVICE", "مرة", "17.25", true)
                .toInput();
        assertEquals(new BigDecimal("17.25"), input.grossPrice());
        assertTrue(input.active());
    }

    @Test
    void rejectsJsonNumberAndMalformedPriceBeforeCatalogCommand() {
        assertEquals("CATALOG_PRICE_TYPE", assertThrows(ApiInputException.class,
                () -> new CatalogItemRequest("خدمة", CATEGORY, "SERVICE", "مرة", 17.25, true)
                        .toInput()).code());
        for (String price : new String[] { "1.234", "-1.00", "1e2", " 1.00" }) {
            assertEquals("CATALOG_PRICE_INVALID", assertThrows(BusinessRuleException.class,
                    () -> new CatalogItemRequest("خدمة", CATEGORY, "SERVICE", "مرة", price, true)
                            .toInput()).code());
        }
    }
}

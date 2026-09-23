package com.rowad.catalog;

import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.validation.ApiInputException;
import java.math.BigDecimal;
import java.util.UUID;

/** Wire contract keeps catalog money as a decimal string, never a JSON number. */
public record CatalogItemRequest(String nameAr, UUID categoryId, String kind,
        String unit, Object grossPrice, Boolean active) {
    public CatalogService.ItemInput toInput() {
        BigDecimal price = null;
        if (grossPrice != null) {
            if (!(grossPrice instanceof String text)) {
                throw ApiInputException.malformed("CATALOG_PRICE_TYPE",
                        "يجب إرسال السعر كنص عشري، لا كرقم JSON.");
            }
            if (text.length() > 10
                    || !text.matches("[0-9]+(?:\\.[0-9]{1,2})?")) {
                throw BusinessRuleException.invalidInput("CATALOG_PRICE_INVALID",
                        "السعر الشامل للضريبة يجب أن يكون رقماً عشرياً بخانتين على الأكثر.");
            }
            price = new BigDecimal(text);
        }
        return new CatalogService.ItemInput(nameAr, categoryId, kind, unit, price, active);
    }
}

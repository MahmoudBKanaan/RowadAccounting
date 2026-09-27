package com.rowad.shared.api;

import com.rowad.shared.validation.CodePointLength;
import com.rowad.orders.OrderLineConfiguration;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/** Input projection only; pricing and catalog version checks remain service work. */
public record OrderItemRequestDto(
        @NotNull(message = "اختر منتجاً أو خدمة.") UUID catalogItemId,
        @NotNull(message = "نسخة المنتج أو الخدمة مطلوبة.")
        @Min(value = 0, message = "نسخة المنتج أو الخدمة غير صالحة.") Long catalogVersion,
        @NotNull(message = "الكمية مطلوبة.") QuantityAmount quantity,
        @CodePointLength(max = 500, message = "ملاحظة البند طويلة جداً.") String note,
        MoneyAmount unitPriceGross,
        OrderLineConfiguration configuration) {
    public OrderItemRequestDto(UUID catalogItemId, Long catalogVersion,
            QuantityAmount quantity, String note, MoneyAmount unitPriceGross) {
        this(catalogItemId, catalogVersion, quantity, note, unitPriceGross, null);
    }
}

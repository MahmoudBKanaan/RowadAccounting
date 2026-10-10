package com.rowad.orders;

import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.shared.validation.AllowedDiscount;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/** Preview accepts selection inputs only; unknown totals/creator fields are rejected. */
public record OrderPreviewRequest(
        UUID orderId,
        @Min(value = 0, message = "نسخة الطلب غير صالحة.") Long orderVersion,
        @NotBlank(message = "طريقة التسعير مطلوبة.")
        @Pattern(regexp = "CATALOG|MANUAL", message = "طريقة التسعير غير صالحة.")
        String pricingMode,
        @NotNull(message = "نسبة الخصم مطلوبة.") @AllowedDiscount Integer discountPercent,
        @NotEmpty(message = "أضف بنداً واحداً على الأقل.")
        @Size(max = 100, message = "لا يمكن إضافة أكثر من مئة بند.")
        List<@NotNull(message = "بند الطلب غير صالح.") @Valid Item> items) {
    public record Item(
            @NotNull(message = "اختر منتجاً أو خدمة.") UUID catalogItemId,
            @Min(value = 0, message = "نسخة المنتج أو الخدمة غير صالحة.") Long catalogVersion,
            @NotNull(message = "الكمية مطلوبة.") QuantityAmount quantity,
            MoneyAmount unitPriceGross,
            UUID savedLineId,
            Boolean refreshCatalog,
            OrderLineConfiguration configuration) {
        public Item(UUID catalogItemId, Long catalogVersion, QuantityAmount quantity,
                MoneyAmount unitPriceGross, UUID savedLineId, Boolean refreshCatalog) {
            this(catalogItemId, catalogVersion, quantity, unitPriceGross,
                    savedLineId, refreshCatalog, null);
        }
    }
}

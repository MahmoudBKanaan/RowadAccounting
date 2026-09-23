package com.rowad.orders;

import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.shared.validation.AllowedDiscount;
import com.rowad.shared.validation.CodePointLength;
import com.rowad.shared.validation.SaudiMobile;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/** No client status, creator, invoice identity, order number or totals. */
public record OrderUpdateRequest(
        @CodePointLength(max = 200, message = "اسم العميل طويل جداً.") String customerName,
        @SaudiMobile String customerPhone,
        @CodePointLength(max = 30, message = "الرقم الضريبي للمشتري طويل جداً.") String buyerVatNumber,
        @CodePointLength(max = 500, message = "عنوان المشتري طويل جداً.") String buyerAddress,
        @NotBlank(message = "طريقة التسعير مطلوبة.")
        @Pattern(regexp = "CATALOG|MANUAL", message = "طريقة التسعير غير صالحة.") String pricingMode,
        @NotNull(message = "نسبة الخصم مطلوبة.") @AllowedDiscount Integer discountPercent,
        @NotEmpty(message = "أضف بنداً واحداً على الأقل.")
        @Size(max = 100, message = "لا يمكن إضافة أكثر من مئة بند.")
        List<@Valid Line> items) {

    public record Line(
            UUID savedLineId,
            @NotNull(message = "اختر منتجاً أو خدمة.") UUID catalogItemId,
            @Min(value = 0, message = "نسخة المنتج أو الخدمة غير صالحة.") Long catalogVersion,
            @NotNull(message = "الكمية مطلوبة.") QuantityAmount quantity,
            @CodePointLength(max = 500, message = "ملاحظة البند طويلة جداً.") String note,
            MoneyAmount unitPriceGross,
            boolean refreshCatalog) {}
}

package com.rowad.shared.api;

import com.rowad.shared.validation.AllowedDiscount;
import com.rowad.shared.validation.CodePointLength;
import com.rowad.shared.validation.SaudiMobile;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/** No client total, creator, order number or financial state may be submitted. */
public record OrderCreateRequestDto(
        @CodePointLength(max = 200, message = "اسم العميل طويل جداً.") String customerName,
        @SaudiMobile String customerPhone,
        @CodePointLength(max = 30, message = "الرقم الضريبي للمشتري طويل جداً.") String buyerVatNumber,
        @CodePointLength(max = 500, message = "عنوان المشتري طويل جداً.") String buyerAddress,
        @NotBlank(message = "طريقة التسعير مطلوبة.")
        @Pattern(regexp = "CATALOG|MANUAL", message = "طريقة التسعير غير صالحة.") String pricingMode,
        @NotNull(message = "نسبة الخصم مطلوبة.") @AllowedDiscount Integer discountPercent,
        @NotEmpty(message = "أضف بنداً واحداً على الأقل.") @Size(max = 100,
                message = "لا يمكن إضافة أكثر من مئة بند.")
        List<@Valid OrderItemRequestDto> items) {
}

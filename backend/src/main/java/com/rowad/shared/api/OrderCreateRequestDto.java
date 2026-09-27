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
        @NotBlank(message = "اسم العميل مطلوب.")
        @CodePointLength(max = 200, message = "اسم العميل طويل جداً.") String customerName,
        @NotBlank(message = "رقم جوال العميل مطلوب.") @SaudiMobile String customerPhone,
        @CodePointLength(max = 30, message = "الرقم الضريبي للمشتري طويل جداً.") String buyerVatNumber,
        @CodePointLength(max = 500, message = "عنوان المشتري طويل جداً.") String buyerAddress,
        @NotBlank(message = "طريقة التسعير مطلوبة.")
        @Pattern(regexp = "CATALOG|MANUAL", message = "طريقة التسعير غير صالحة.") String pricingMode,
        @NotNull(message = "نسبة الخصم مطلوبة.") @AllowedDiscount Integer discountPercent,
        @NotEmpty(message = "أضف بنداً واحداً على الأقل.") @Size(max = 100,
                message = "لا يمكن إضافة أكثر من مئة بند.")
        List<@Valid OrderItemRequestDto> items,
        String billingType, String buyerIdType,
        @CodePointLength(max = 30, message = "رقم تعريف الشركة طويل جداً.") String buyerIdNumber,
        @CodePointLength(max = 200, message = "اسم الشارع طويل جداً.") String buyerStreet,
        @CodePointLength(max = 4, message = "رقم المبنى طويل جداً.") String buyerBuildingNumber,
        @CodePointLength(max = 100, message = "اسم الحي طويل جداً.") String buyerDistrict,
        @CodePointLength(max = 100, message = "اسم المدينة طويل جداً.") String buyerCity,
        @CodePointLength(max = 5, message = "الرمز البريدي طويل جداً.") String buyerPostalCode,
        String buyerCountryCode) {
    public OrderCreateRequestDto(String customerName, String customerPhone,
            String buyerVatNumber, String buyerAddress, String pricingMode,
            Integer discountPercent, List<OrderItemRequestDto> items) {
        this(customerName, customerPhone, buyerVatNumber, buyerAddress, pricingMode,
                discountPercent, items, null, null, null, null, null, null,
                null, null, null);
    }
}

package com.rowad.orders;

import com.rowad.operations.BusinessRuleException;
import java.util.Set;

/** Buyer data gathered for later use in the separate official invoicing system. */
public record BuyerBilling(String billingType, String vatNumber, String address,
        String idType, String idNumber, String street, String buildingNumber,
        String district, String city, String postalCode, String countryCode) {
    private static final Set<String> OTHER_IDS = Set.of("TIN", "CRN", "MOM", "MLS",
            "700", "SAG", "NAT", "GCC", "IQA", "PAS", "OTH");

    public static BuyerBilling normalize(String billingType, String vatNumber,
            String legacyAddress, String idType, String idNumber, String street,
            String buildingNumber, String district, String city, String postalCode,
            String countryCode) {
        String type = text(billingType);
        boolean legacy = type == null;
        if (legacy) type = "CUSTOMER"; // Existing API clients and saved orders.
        if ("CUSTOMER".equals(type)) {
            return new BuyerBilling(type, legacy ? text(vatNumber) : null,
                    legacy ? text(legacyAddress) : null, null, null, null, null,
                    null, null, null, null);
        }
        if (!"COMPANY".equals(type)) invalid("نوع الفاتورة غير صالح.");
        String identifier = text(idType);
        String vat = text(vatNumber);
        String other = text(idNumber);
        if (identifier == null && vat != null) identifier = "VAT";
        if ("VAT".equals(identifier)) {
            if (vat == null || !vat.matches("3[0-9]{13}3"))
                invalid("الرقم الضريبي للشركة يجب أن يتكون من ١٥ رقماً ويبدأ وينتهي بالرقم ٣.");
            other = null;
        } else if (identifier != null && OTHER_IDS.contains(identifier)) {
            if (other == null || !other.matches("[A-Za-z0-9]{1,30}"))
                invalid("أدخل رقم تعريف الشركة بحروف وأرقام إنجليزية فقط.");
            vat = null;
        } else invalid("اختر الرقم الضريبي أو نوع تعريف الشركة.");

        String road = required(street, 200, "اسم الشارع مطلوب.");
        String building = required(buildingNumber, 4, "رقم المبنى مطلوب.");
        String area = required(district, 100, "الحي مطلوب.");
        String town = required(city, 100, "المدينة مطلوبة.");
        String postal = required(postalCode, 5, "الرمز البريدي مطلوب.");
        String country = text(countryCode);
        if (country == null) country = "SA";
        if (!"SA".equals(country)) invalid("هذا النموذج مخصص لعناوين الشركات في السعودية.");
        if (!building.matches("[0-9]{4}")) invalid("رقم المبنى يجب أن يتكون من ٤ أرقام.");
        if (!postal.matches("[0-9]{5}")) invalid("الرمز البريدي يجب أن يتكون من ٥ أرقام.");
        String address = road + "، مبنى " + building + "، " + area + "، " + town
                + "، " + postal + "، السعودية";
        if (address.codePointCount(0, address.length()) > 500)
            invalid("عنوان الشركة طويل جداً.");
        return new BuyerBilling(type, vat, address, identifier, other, road, building,
                area, town, postal, country);
    }

    private static String required(String value, int max, String message) {
        String result = text(value);
        if (result == null || result.codePointCount(0, result.length()) > max) invalid(message);
        return result;
    }

    private static String text(String value) {
        if (value == null) return null;
        String trimmed = value.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static void invalid(String message) {
        throw BusinessRuleException.invalidInput("BUYER_BILLING_INVALID", message);
    }
}

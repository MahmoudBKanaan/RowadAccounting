package com.rowad.orders;

import com.rowad.operations.BusinessRuleException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BuyerBillingTests {
    @Test void companyWithVatKeepsStructuredSaudiAddress() {
        BuyerBilling buyer = BuyerBilling.normalize("COMPANY", "300000000000003", null,
                "VAT", null, "شارع الملك", "1234", "العليا", "الرياض", "12345", "SA");
        assertEquals("COMPANY", buyer.billingType());
        assertEquals("300000000000003", buyer.vatNumber());
        assertEquals("12345", buyer.postalCode());
        assertTrue(buyer.address().contains("شارع الملك"));
    }

    @Test void unregisteredCompanyNeedsAllowedIdentifierAndCompleteAddress() {
        BuyerBilling buyer = BuyerBilling.normalize("COMPANY", null, null,
                "CRN", "1010123456", "King Road", "1234", "Olaya", "Riyadh",
                "12345", "SA");
        assertNull(buyer.vatNumber());
        assertEquals("CRN", buyer.idType());
        assertThrows(BusinessRuleException.class, () -> BuyerBilling.normalize("COMPANY",
                null, null, "CRN", null, "King Road", "1234", "Olaya", "Riyadh",
                "12345", "SA"));
        assertThrows(BusinessRuleException.class, () -> BuyerBilling.normalize("COMPANY",
                null, null, "CRN", "1010123456", "King Road", "1234", "Olaya",
                "Riyadh", "1234", "SA"));
    }

    @Test void customerHasNoBusinessAddressRequirement() {
        BuyerBilling buyer = BuyerBilling.normalize("CUSTOMER", null, null,
                null, null, null, null, null, null, null, null);
        assertEquals("CUSTOMER", buyer.billingType());
        assertNull(buyer.address());
    }
}

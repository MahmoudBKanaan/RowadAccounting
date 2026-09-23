package com.rowad.reporting;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.validation.ApiInputException;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import static org.junit.jupiter.api.Assertions.*;

class ReportRegistryTests {
    private final ReportRegistry registry = new ReportRegistry();

    @Test
    void exactlyEightFixedFamiliesHaveArabicContractFields() {
        assertEquals(Set.of("order-register", "current-financial-position",
                "payment-refund-activity", "sales-by-employee", "products-services",
                "internal-vat", "task-overview", "technician-activity"), registry.keys());
        for (var definition : registry.all()) {
            assertFalse(definition.columns().isEmpty());
            assertFalse(definition.summaries().isEmpty());
            assertFalse(definition.dateBases().isEmpty());
            assertTrue(definition.label().codePoints().anyMatch(c -> c >= 0x600 && c <= 0x6ff));
            assertTrue(definition.columns().stream().allMatch(field ->
                    field.label().codePoints().anyMatch(c -> c >= 0x600 && c <= 0x6ff)));
        }
        assertThrows(BusinessRuleException.class, () -> registry.require("profit"));
        assertThrows(BusinessRuleException.class, () -> registry.require("payment-method"));
    }

    @Test
    void filtersRejectCrossFamilyFieldsAndUnapprovedDateBasis() {
        var register = registry.require("order-register");
        var parsed = ReportFilter.parse(register, Map.of("from", "2026-09-01",
                "to", "2026-09-30", "status", "PAID", "size", "100"));
        assertEquals("creation", parsed.dateBasis());
        assertEquals(LocalDate.of(2026, 9, 30), parsed.to());
        assertEquals(100, parsed.size());
        assertThrows(ApiInputException.class, () -> ReportFilter.parse(register,
                Map.of("dateBasis", "event")));
        assertThrows(ApiInputException.class, () -> ReportFilter.parse(register,
                Map.of("technicianId", UUID.randomUUID().toString())));
        assertThrows(ApiInputException.class, () -> ReportFilter.parse(register,
                Map.of("sort", "gross;DROP TABLE sales_order")));
        assertThrows(ApiInputException.class, () -> ReportFilter.parse(register,
                Map.of("status", "COMPLETED")));
        assertThrows(ApiInputException.class, () -> ReportFilter.parse(register,
                Map.of("from", "2026-09-30", "to", "2026-09-01")));
        assertEquals("event", ReportFilter.parse(registry.require("payment-refund-activity"),
                Map.of()).dateBasis());
        assertEquals("start", ReportFilter.parse(registry.require("technician-activity"),
                Map.of()).dateBasis());
    }

    @Test
    void delegatedReadAndExportGrantsAreIndependentOfManagerMembership() {
        AuthorizationPolicy policy = new AuthorizationPolicy(null);
        UUID id = UUID.randomUUID();
        policy.requireReportRead(new AuthorizationPolicy.Actor(id, Set.of("reports.read"), false));
        policy.requireReportExport(new AuthorizationPolicy.Actor(id, Set.of("reports.export"), false));
        assertThrows(AccessDeniedException.class, () -> policy.requireReportExport(
                new AuthorizationPolicy.Actor(id, Set.of("reports.read"), false)));
        assertThrows(AccessDeniedException.class, () -> policy.requireReportRead(
                new AuthorizationPolicy.Actor(id, Set.of(), true)));
    }
}

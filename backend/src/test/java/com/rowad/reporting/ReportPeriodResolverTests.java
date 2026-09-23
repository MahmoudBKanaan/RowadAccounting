package com.rowad.reporting;

import com.rowad.reporting.ReportPeriodResolver.DateBasis;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ReportPeriodResolverTests {
    private final ReportPeriodResolver periods = new ReportPeriodResolver();

    @Test void inclusiveRiyadhDaysBecomeHalfOpenUtcMidnights() {
        var period = periods.resolve(ReportType.ORDER_REGISTER, DateBasis.CREATION,
                LocalDate.of(2026, 9, 30), LocalDate.of(2026, 9, 30));
        assertEquals(Instant.parse("2026-09-29T21:00:00Z"), period.startInclusive());
        assertEquals(Instant.parse("2026-09-30T21:00:00Z"), period.endExclusive());
        assertTrue(Instant.parse("2026-09-30T20:59:59.999999Z")
                .isBefore(period.endExclusive()));
        assertFalse(Instant.parse("2026-09-30T21:00:00Z")
                .isBefore(period.endExclusive()));
    }

    @Test void eachFamilyRejectsAnUnrelatedDateBasis() {
        assertThrows(IllegalArgumentException.class, () -> periods.resolve(
                ReportType.ORDER_REGISTER, DateBasis.ISSUE,
                LocalDate.now(), LocalDate.now()));
        assertThrows(IllegalArgumentException.class, () -> periods.resolve(
                ReportType.PAYMENT_REFUND_ACTIVITY, DateBasis.CREATION,
                LocalDate.now(), LocalDate.now()));
        assertThrows(IllegalArgumentException.class, () -> periods.resolve(
                ReportType.TASK_OVERVIEW, DateBasis.ISSUE,
                LocalDate.now(), LocalDate.now()));
        assertThrows(IllegalArgumentException.class, () -> periods.resolve(
                ReportType.TECHNICIAN_ACTIVITY, DateBasis.CREATION,
                LocalDate.now(), LocalDate.now()));
        assertThrows(IllegalArgumentException.class, () -> periods.resolve(
                ReportType.PRODUCTS_AND_SERVICES, DateBasis.CREATION,
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 9, 30)));
    }

    @Test void registryFilterVocabularyKeepsOpenBoundsAndExplicitIssueBasis() {
        ReportRegistry registry = new ReportRegistry();
        var definition = registry.require("products-services");
        var filter = ReportFilter.parse(definition,
                Map.of("dateBasis", "issue", "to", "2026-09-30"));
        var period = periods.resolve(definition, filter);
        assertEquals(DateBasis.ISSUE, period.basis());
        assertNull(period.startInclusive());
        assertEquals(Instant.parse("2026-09-30T21:00:00Z"), period.endExclusive());
        assertThrows(IllegalArgumentException.class, () -> new ReportPeriodResolver.Period(
                ReportType.ORDER_REGISTER, DateBasis.ISSUE,
                Instant.parse("2026-09-29T21:00:00Z"),
                Instant.parse("2026-09-30T21:00:00Z")));
    }

    @Test void everyRegisteredFamilyAndBasisHasOneExplicitResolverMapping() {
        ReportRegistry registry = new ReportRegistry();
        for (var definition : registry.all()) {
            for (String basis : definition.dateBases().keySet()) {
                var filter = ReportFilter.parse(definition, Map.of("dateBasis", basis));
                var resolved = periods.resolve(definition, filter);
                assertNull(resolved.startInclusive());
                assertNull(resolved.endExclusive());
            }
        }
    }
}

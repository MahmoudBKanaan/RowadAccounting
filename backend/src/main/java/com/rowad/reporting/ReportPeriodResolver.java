package com.rowad.reporting;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;

/** Explicit report-family date semantics and inclusive Riyadh calendar days. */
@Component
public class ReportPeriodResolver {
    private static final ZoneId RIYADH = ZoneId.of("Asia/Riyadh");
    private static final Map<ReportType, EnumSet<DateBasis>> ALLOWED = allowed();

    public enum DateBasis {
        CREATION, ISSUE, EVENT, TASK_START, TASK_END
    }

    public record Period(ReportType family, DateBasis basis,
            Instant startInclusive, Instant endExclusive) {
        public Period {
            Objects.requireNonNull(family);
            Objects.requireNonNull(basis);
            if (!ALLOWED.get(family).contains(basis))
                throw new IllegalArgumentException("Date basis " + basis
                        + " is not valid for " + family);
            if (startInclusive != null && endExclusive != null
                    && !startInclusive.isBefore(endExclusive))
                throw new IllegalArgumentException("Period end must follow start");
        }
    }

    public Period resolve(ReportType family, DateBasis basis,
            LocalDate firstDay, LocalDate lastDayInclusive) {
        Objects.requireNonNull(family, "Report family is required");
        Objects.requireNonNull(basis, "Date basis is required");
        if (!ALLOWED.get(family).contains(basis))
            throw new IllegalArgumentException("Date basis " + basis
                    + " is not valid for " + family);
        if (firstDay != null && lastDayInclusive != null
                && lastDayInclusive.isBefore(firstDay))
            throw new IllegalArgumentException("Last day precedes first day");
        return new Period(family, basis,
                firstDay == null ? null : firstDay.atStartOfDay(RIYADH).toInstant(),
                lastDayInclusive == null ? null
                        : lastDayInclusive.plusDays(1).atStartOfDay(RIYADH).toInstant());
    }

    /** Adapt the validated 15.01 filter vocabulary without guessing a basis. */
    public Period resolve(ReportRegistry.Definition definition, ReportFilter filter) {
        Objects.requireNonNull(definition);
        Objects.requireNonNull(filter);
        if (!definition.dateBases().containsKey(filter.dateBasis()))
            throw new IllegalArgumentException("Date basis is not valid for " + definition.key());
        ReportType family = switch (definition.key()) {
            case "order-register" -> ReportType.ORDER_REGISTER;
            case "current-financial-position" -> ReportType.CURRENT_FINANCIAL_POSITION;
            case "payment-refund-activity" -> ReportType.PAYMENT_REFUND_ACTIVITY;
            case "sales-by-employee" -> ReportType.SALES_BY_EMPLOYEE;
            case "products-services" -> ReportType.PRODUCTS_AND_SERVICES;
            case "internal-vat" -> ReportType.INTERNAL_VAT_SUMMARY;
            case "task-overview" -> ReportType.TASK_OVERVIEW;
            case "technician-activity" -> ReportType.TECHNICIAN_ACTIVITY;
            default -> throw new IllegalArgumentException("Unknown report family");
        };
        DateBasis basis = switch (filter.dateBasis()) {
            case "creation" -> DateBasis.CREATION;
            case "issue" -> DateBasis.ISSUE;
            case "event" -> DateBasis.EVENT;
            case "start" -> DateBasis.TASK_START;
            case "finish" -> DateBasis.TASK_END;
            default -> throw new IllegalArgumentException("Unknown date basis");
        };
        return resolve(family, basis, filter.from(), filter.to());
    }

    private static Map<ReportType, EnumSet<DateBasis>> allowed() {
        Map<ReportType, EnumSet<DateBasis>> values = new EnumMap<>(ReportType.class);
        values.put(ReportType.ORDER_REGISTER, EnumSet.of(DateBasis.CREATION));
        values.put(ReportType.CURRENT_FINANCIAL_POSITION, EnumSet.of(DateBasis.CREATION));
        values.put(ReportType.PAYMENT_REFUND_ACTIVITY, EnumSet.of(DateBasis.EVENT));
        values.put(ReportType.SALES_BY_EMPLOYEE,
                EnumSet.of(DateBasis.CREATION, DateBasis.ISSUE));
        values.put(ReportType.PRODUCTS_AND_SERVICES,
                EnumSet.of(DateBasis.CREATION, DateBasis.ISSUE));
        values.put(ReportType.INTERNAL_VAT_SUMMARY,
                EnumSet.of(DateBasis.ISSUE, DateBasis.EVENT));
        values.put(ReportType.TASK_OVERVIEW,
                EnumSet.of(DateBasis.CREATION, DateBasis.TASK_START, DateBasis.TASK_END));
        values.put(ReportType.TECHNICIAN_ACTIVITY,
                EnumSet.of(DateBasis.TASK_START, DateBasis.TASK_END));
        return Map.copyOf(values);
    }
}

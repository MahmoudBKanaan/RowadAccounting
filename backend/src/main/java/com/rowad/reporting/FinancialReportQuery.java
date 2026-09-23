package com.rowad.reporting;

import com.rowad.payments.FinancialEventQuery;
import com.rowad.reporting.ReportPeriodResolver.DateBasis;
import java.time.LocalDate;
import java.util.Objects;
import org.springframework.stereotype.Service;

/** Shared date and measure foundation for future authorized financial reports. */
@Service
public class FinancialReportQuery {
    private final FinancialEventQuery events;
    private final ReportPeriodResolver periods;

    public FinancialReportQuery(FinancialEventQuery events, ReportPeriodResolver periods) {
        this.events = events;
        this.periods = periods;
    }

    public FinancialEventQuery.CurrentPosition currentPosition() {
        return events.currentPosition();
    }

    /** The displayed end date is inclusive; SQL receives the next local midnight. */
    public FinancialEventQuery.PeriodActivity activity(LocalDate firstDay,
            LocalDate lastDayInclusive) {
        Objects.requireNonNull(firstDay);
        Objects.requireNonNull(lastDayInclusive);
        var period = periods.resolve(ReportType.PAYMENT_REFUND_ACTIVITY,
                DateBasis.EVENT, firstDay, lastDayInclusive);
        return events.period(period.startInclusive(), period.endExclusive());
    }
}

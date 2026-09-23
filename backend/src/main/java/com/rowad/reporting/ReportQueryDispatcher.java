package com.rowad.reporting;

import com.rowad.operations.BusinessRuleException;
import org.springframework.stereotype.Component;

/** Fixed family dispatch shared by screen reads and export materialization. */
@Component
public final class ReportQueryDispatcher {
    private final ReportPeriodResolver periods;
    private final OrderRegisterQuery orderRegister;
    private final CurrentFinancialPositionQuery currentPosition;
    private final PaymentRefundActivityQuery paymentRefundActivity;
    private final EmployeeSalesQuery employeeSales;
    private final ProductServiceQuery productService;
    private final InternalVatQuery internalVat;
    private final TaskOverviewQuery taskOverview;
    private final TechnicianActivityQuery technicianActivity;

    public ReportQueryDispatcher(ReportPeriodResolver periods,
            OrderRegisterQuery orderRegister, CurrentFinancialPositionQuery currentPosition,
            PaymentRefundActivityQuery paymentRefundActivity, EmployeeSalesQuery employeeSales,
            ProductServiceQuery productService, InternalVatQuery internalVat,
            TaskOverviewQuery taskOverview, TechnicianActivityQuery technicianActivity) {
        this.periods = periods;
        this.orderRegister = orderRegister;
        this.currentPosition = currentPosition;
        this.paymentRefundActivity = paymentRefundActivity;
        this.employeeSales = employeeSales;
        this.productService = productService;
        this.internalVat = internalVat;
        this.taskOverview = taskOverview;
        this.technicianActivity = technicianActivity;
    }

    public ReportResult read(ReportRegistry.Definition definition, ReportFilter filter) {
        ReportPeriodResolver.Period period = periods.resolve(definition, filter);
        return switch (definition.key()) {
            case "order-register" -> orderRegister.read(definition, filter, period);
            case "current-financial-position" -> currentPosition.read(definition, filter, period);
            case "payment-refund-activity" -> paymentRefundActivity.read(definition, filter, period);
            case "sales-by-employee" -> employeeSales.read(definition, filter, period);
            case "products-services" -> productService.read(definition, filter, period);
            case "internal-vat" -> internalVat.read(definition, filter, period);
            case "task-overview" -> taskOverview.read(definition, filter, period);
            case "technician-activity" -> technicianActivity.read(definition, filter, period);
            default -> throw BusinessRuleException.unavailable("REPORT_READ_NOT_READY",
                    "بيانات هذا التقرير لم تُفعّل بعد.");
        };
    }
}

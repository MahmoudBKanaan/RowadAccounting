package com.rowad.reporting;

import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.validation.ApiInputException;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReportControllerTests {
    private final ReportAuthorization authorization = mock(ReportAuthorization.class);
    private final OrderRegisterQuery orderRegister = mock(OrderRegisterQuery.class);
    private final CurrentFinancialPositionQuery currentPosition = mock(CurrentFinancialPositionQuery.class);
    private final PaymentRefundActivityQuery paymentRefundActivity =
            mock(PaymentRefundActivityQuery.class);
    private final EmployeeSalesQuery employeeSales = mock(EmployeeSalesQuery.class);
    private final ProductServiceQuery productService = mock(ProductServiceQuery.class);
    private final InternalVatQuery internalVat = mock(InternalVatQuery.class);
    private final TaskOverviewQuery taskOverview = mock(TaskOverviewQuery.class);
    private final TechnicianActivityQuery technicianActivity = mock(TechnicianActivityQuery.class);
    private final ReportController controller = new ReportController(authorization,
            new ReportRegistry(), new ReportQueryDispatcher(new ReportPeriodResolver(),
                    orderRegister, currentPosition, paymentRefundActivity, employeeSales,
                    productService, internalVat, taskOverview, technicianActivity));

    @Test
    void accessIsCheckedBeforeTypeOrFilterDetails() {
        doThrow(new AccessDeniedException("denied")).when(authorization).requireRead();
        assertThrows(AccessDeniedException.class, () -> controller.get("unknown", new LinkedMultiValueMap<>()));
    }

    @Test
    void registeredTypesValidateInputsWithoutReturningInventedRows() {
        controller.get("order-register", new LinkedMultiValueMap<>());
        controller.get("current-financial-position", new LinkedMultiValueMap<>());
        controller.get("payment-refund-activity", new LinkedMultiValueMap<>());
        controller.get("sales-by-employee", new LinkedMultiValueMap<>());
        controller.get("products-services", new LinkedMultiValueMap<>());
        MultiValueMap<String, String> vat = new LinkedMultiValueMap<>();
        vat.add("dateBasis", "issue");
        controller.get("internal-vat", vat);
        controller.get("task-overview", new LinkedMultiValueMap<>());
        controller.get("technician-activity", new LinkedMultiValueMap<>());
        verify(orderRegister).read(any(), any(), any());
        verify(currentPosition).read(any(), any(), any());
        verify(paymentRefundActivity).read(any(), any(), any());
        verify(employeeSales).read(any(), any(), any());
        verify(productService).read(any(), any(), any());
        verify(internalVat).read(any(), any(), any());
        verify(taskOverview).read(any(), any(), any());
        verify(technicianActivity).read(any(), any(), any());
        BusinessRuleException missing = assertThrows(BusinessRuleException.class,
                () -> controller.get("profit", new LinkedMultiValueMap<>()));
        assertEquals("REPORT_NOT_FOUND", missing.code());
        MultiValueMap<String, String> unknown = new LinkedMultiValueMap<>();
        unknown.add("paymentMethod", "cash");
        assertThrows(ApiInputException.class, () -> controller.get("order-register", unknown));
        MultiValueMap<String, String> duplicate = new LinkedMultiValueMap<>();
        duplicate.add("status", "PAID");
        duplicate.add("status", "REFUNDED");
        assertThrows(ApiInputException.class, () -> controller.get("order-register", duplicate));
        assertThrows(ApiInputException.class,
                () -> controller.get("internal-vat", new LinkedMultiValueMap<>()));
        verify(authorization, atLeast(8)).requireRead();
    }
}

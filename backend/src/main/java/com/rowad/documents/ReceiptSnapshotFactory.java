package com.rowad.documents;

import com.rowad.shared.api.MoneyAmount;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Captures a manual installment and its order snapshot immutably. */
@Component
public final class ReceiptSnapshotFactory {
    public record Input(CompanySnapshotInput company, OrderDocumentInput order,
            LogoSnapshotInput logo, UUID paymentId, UUID cashierId,
            String cashierDisplayName, String receiptNumber, Instant paidAt,
            UUID invoiceIdAtPayment, String invoiceNumberAtPayment,
            MoneyAmount paidNet, MoneyAmount paidVat, MoneyAmount paidGross) {}

    public DocumentSnapshot create(Input input) {
        return create(input, input.paidGross(), true, true);
    }

    public DocumentSnapshot create(Input input, MoneyAmount totalPaid, boolean complete) {
        return create(input, totalPaid, complete, false);
    }

    private DocumentSnapshot create(Input input, MoneyAmount totalPaid,
            boolean complete, boolean legacyFullPayment) {
        Objects.requireNonNull(input);
        Objects.requireNonNull(input.company());
        Objects.requireNonNull(input.order());
        Objects.requireNonNull(input.paymentId());
        Objects.requireNonNull(input.cashierId());
        Objects.requireNonNull(input.paidAt());
        if (input.cashierDisplayName() == null || input.cashierDisplayName().isBlank()
                || input.receiptNumber() == null
                || !input.receiptNumber().matches("R-[0-9]{8}")
                || (input.invoiceIdAtPayment() == null) != (input.invoiceNumberAtPayment() == null)
                || input.invoiceNumberAtPayment() != null
                    && !input.invoiceNumberAtPayment().matches("I-[0-9]{8}")
                || input.paidGross().value().signum() <= 0
                || !input.paidNet().value().add(input.paidVat().value())
                    .equals(input.paidGross().value())
                || totalPaid == null || totalPaid.value().compareTo(input.paidGross().value()) < 0
                || totalPaid.value().compareTo(input.order().grossTotal().value()) > 0
                || (legacyFullPayment && (!input.order().netAmount().equals(input.paidNet())
                    || !input.order().vatAmount().equals(input.paidVat())))
                || complete != (totalPaid.value().compareTo(input.order().grossTotal().value()) == 0)) {
            throw new IllegalArgumentException("Receipt payment and order balance must reconcile");
        }
        String version = complete ? (legacyFullPayment
                ? TaxInvoicePreviewTemplateV2.VERSION : "tax-invoice-preview-v3")
                : "installment-receipt-v1";
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("schemaVersion", 1);
        payload.put("documentType", "RECEIPT");
        payload.put("number", input.receiptNumber());
        payload.put("issuedAt", input.paidAt().toString());
        payload.put("paymentId", input.paymentId().toString());
        payload.put("issuedBy", input.cashierId().toString());
        payload.put("cashierDisplayName", input.cashierDisplayName());
        payload.put("invoiceIdAtPayment", input.invoiceIdAtPayment() == null
                ? null : input.invoiceIdAtPayment().toString());
        payload.put("invoiceNumberAtPayment", input.invoiceNumberAtPayment());
        payload.put("paidNet", input.paidNet().asJson());
        payload.put("paidVat", input.paidVat().asJson());
        payload.put("paidGross", input.paidGross().asJson());
        if (!legacyFullPayment) {
            payload.put("totalPaid", totalPaid.asJson());
            payload.put("remainingBalance", new MoneyAmount(input.order().grossTotal().value()
                    .subtract(totalPaid.value())).asJson());
            payload.put("paymentDocumentKind", complete ? "FULL_INVOICE" : "INSTALLMENT_RECEIPT");
        }
        payload.put("company", input.company().asSnapshotMap());
        payload.put("order", DocumentSnapshotContent.order(input.order()));
        payload.put("assets", DocumentSnapshotContent.assets(input.company(),
                input.logo(), version));

        Input fullInvoiceInput = complete ? new Input(input.company(), input.order(), input.logo(),
                input.paymentId(), input.cashierId(), input.cashierDisplayName(),
                input.receiptNumber(), input.paidAt(), input.invoiceIdAtPayment(),
                input.invoiceNumberAtPayment(), input.order().netAmount(),
                input.order().vatAmount(), input.order().grossTotal()) : null;
        String html = complete ? TaxInvoicePreviewTemplateV2.render(fullInvoiceInput)
                : InstallmentReceiptTemplateV1.render(input, totalPaid);
        return new DocumentSnapshot(payload, html, version,
                input.company().logoAssetId(), input.company().logoVersion());
    }
}

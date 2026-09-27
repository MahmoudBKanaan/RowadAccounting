package com.rowad.documents;

import com.rowad.shared.api.MoneyAmount;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Captures the full manual payment as an immutable receipt snapshot. */
@Component
public final class ReceiptSnapshotFactory {
    public record Input(CompanySnapshotInput company, OrderDocumentInput order,
            LogoSnapshotInput logo, UUID paymentId, UUID cashierId,
            String cashierDisplayName, String receiptNumber, Instant paidAt,
            UUID invoiceIdAtPayment, String invoiceNumberAtPayment,
            MoneyAmount paidNet, MoneyAmount paidVat, MoneyAmount paidGross) {}

    public DocumentSnapshot create(Input input) {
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
                || !input.order().netAmount().equals(input.paidNet())
                || !input.order().vatAmount().equals(input.paidVat())
                || !input.order().grossTotal().equals(input.paidGross())) {
            throw new IllegalArgumentException("Receipt must match the full recorded payment");
        }
        String version = TaxInvoicePreviewTemplateV2.VERSION;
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
        payload.put("company", input.company().asSnapshotMap());
        payload.put("order", DocumentSnapshotContent.order(input.order()));
        payload.put("assets", DocumentSnapshotContent.assets(input.company(),
                input.logo(), version));

        String html = TaxInvoicePreviewTemplateV2.render(input);
        return new DocumentSnapshot(payload, html, version,
                input.company().logoAssetId(), input.company().logoVersion());
    }
}

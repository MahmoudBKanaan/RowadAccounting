package com.rowad.documents;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Pure issue-time invoice snapshot; payment state is never read or captured. */
@Component
public final class InvoiceSnapshotFactory {
    public record Input(CompanySnapshotInput company, OrderDocumentInput order,
            LogoSnapshotInput logo, UUID issuerId, String issuerDisplayName,
            String invoiceNumber, Instant issuedAt) {}

    public DocumentSnapshot create(Input input) {
        Objects.requireNonNull(input);
        Objects.requireNonNull(input.company());
        Objects.requireNonNull(input.order());
        Objects.requireNonNull(input.issuerId());
        Objects.requireNonNull(input.issuedAt());
        if (input.issuerDisplayName() == null || input.issuerDisplayName().isBlank()
                || input.invoiceNumber() == null
                || !input.invoiceNumber().matches("I-[0-9]{8}")) {
            throw new IllegalArgumentException("Invoice actor and number required");
        }
        String version = InvoiceTemplateV2.VERSION;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("schemaVersion", 1);
        payload.put("documentType", "INVOICE");
        payload.put("number", input.invoiceNumber());
        payload.put("issuedAt", input.issuedAt().toString());
        payload.put("issuedBy", input.issuerId().toString());
        payload.put("issuerDisplayName", input.issuerDisplayName());
        payload.put("company", input.company().asSnapshotMap());
        payload.put("order", DocumentSnapshotContent.order(input.order()));
        payload.put("assets", DocumentSnapshotContent.assets(input.company(),
                input.logo(), version));

        String html = InvoiceTemplateV2.render(input.company(), input.order(), input.logo(),
                input.invoiceNumber(), input.issuedAt(), input.issuerDisplayName());
        return new DocumentSnapshot(payload, html, version,
                input.company().logoAssetId(), input.company().logoVersion());
    }
}

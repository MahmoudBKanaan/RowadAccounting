package com.rowad.documents;

import com.rowad.catalog.BrandAssetRepository;
import com.rowad.documents.render.LocalPdfRenderer;
import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.api.QuantityAmount;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Renders older retained payment snapshots into the current tax-invoice layout. */
@Service
public class TaxInvoicePreviewService {
    private final DocumentSnapshotStore snapshots;
    private final BrandAssetRepository assets;
    private final LocalPdfRenderer renderer;

    public TaxInvoicePreviewService(DocumentSnapshotStore snapshots,
            BrandAssetRepository assets, LocalPdfRenderer renderer) {
        this.snapshots = snapshots;
        this.assets = assets;
        this.renderer = renderer;
    }

    public byte[] renderLegacy(UUID receiptId) {
        var snapshot = snapshots.loadReceipt(receiptId);
        return renderer.renderReportHtml(TaxInvoicePreviewTemplateV2.render(input(snapshot)));
    }

    ReceiptSnapshotFactory.Input input(DocumentSnapshot snapshot) {
        Map<String, Object> root = snapshot.payload();
        if (!"RECEIPT".equals(root.get("documentType"))) {
            throw new IllegalStateException("Expected retained payment document");
        }
        Map<String, Object> c = map(root.get("company"));
        UUID logoId = uuid(c.get("logoAssetId"));
        Integer logoVersion = c.get("logoVersion") == null ? null
                : ((Number) c.get("logoVersion")).intValue();
        CompanySnapshotInput company = new CompanySnapshotInput(
                string(c.get("legalName")), string(c.get("commercialRegistration")),
                string(c.get("vatRegistration")), string(c.get("address")),
                string(c.get("phone")), string(c.get("email")),
                string(c.get("website")), string(c.get("currency")),
                string(c.get("timeZone")), logoId, logoVersion,
                ((Number) c.get("settingsVersion")).longValue());
        LogoSnapshotInput logo = null;
        if (logoId != null) {
            var asset = assets.find(logoId);
            if (asset == null || asset.version() != logoVersion) {
                throw new IllegalStateException("Retained payment logo is missing");
            }
            logo = new LogoSnapshotInput(asset.id(), asset.version(),
                    asset.checksum(), asset.imageData());
        }
        Map<String, Object> o = map(root.get("order"));
        Map<String, Object> buyer = map(o.get("buyer"));
        Map<String, Object> totals = map(o.get("totals"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> savedLines = (List<Map<String, Object>>) o.get("lines");
        List<OrderDocumentInput.Line> lines = savedLines.stream().map(l ->
                new OrderDocumentInput.Line(((Number) l.get("position")).intValue(),
                        uuid(l.get("catalogItemId")), string(l.get("categoryCode")),
                        string(l.get("categoryNameAr")), string(l.get("kind")),
                        string(l.get("nameAr")), string(l.get("unit")),
                        new QuantityAmount(decimal(l.get("quantity"))),
                        string(l.get("note")), money(l.get("catalogUnitGross")),
                        money(l.get("appliedUnitGross")),
                        money(l.get("grossBeforeDiscount")), money(l.get("discountAmount")),
                        money(l.get("netAmount")), money(l.get("vatAmount")),
                        money(l.get("grossAfterDiscount")),
                        ((Number) l.get("vatRatePercent")).intValue())).toList();
        OrderDocumentInput order = new OrderDocumentInput(uuid(o.get("id")),
                string(o.get("number")), string(o.get("creatorDisplayName")),
                Instant.parse(string(o.get("createdAt"))), string(buyer.get("name")),
                string(buyer.get("phone")), string(buyer.get("vatNumber")),
                string(buyer.get("address")), lines, money(totals.get("beforeDiscount")),
                money(totals.get("discount")), money(totals.get("net")),
                money(totals.get("vat")), money(totals.get("gross")),
                string(buyer.get("billingType")), string(buyer.get("idType")),
                string(buyer.get("idNumber")));
        return new ReceiptSnapshotFactory.Input(company, order, logo,
                uuid(root.get("paymentId")), uuid(root.get("issuedBy")),
                string(root.get("cashierDisplayName")), string(root.get("number")),
                Instant.parse(string(root.get("issuedAt"))),
                uuid(root.get("invoiceIdAtPayment")),
                string(root.get("invoiceNumberAtPayment")), money(root.get("paidNet")),
                money(root.get("paidVat")), money(root.get("paidGross")));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    private static String string(Object value) {
        return value == null ? null : value.toString();
    }

    private static UUID uuid(Object value) {
        return value == null ? null : UUID.fromString(value.toString());
    }

    private static BigDecimal decimal(Object value) {
        return new BigDecimal(value.toString());
    }

    private static MoneyAmount money(Object value) {
        return new MoneyAmount(decimal(value));
    }
}

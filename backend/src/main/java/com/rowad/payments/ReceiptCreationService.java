package com.rowad.payments;

import com.rowad.catalog.BrandAssetRepository;
import com.rowad.catalog.CompanySettingsService;
import com.rowad.documents.CompanySnapshotInput;
import com.rowad.documents.DocumentSnapshot;
import com.rowad.documents.DocumentSnapshotStore;
import com.rowad.documents.LogoSnapshotInput;
import com.rowad.documents.ReceiptNumberService;
import com.rowad.documents.ReceiptSnapshotFactory;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.api.MoneyAmount;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Creates the immutable receipt exactly at payment time inside the caller's transaction. */
@Service
public class ReceiptCreationService {
    private final PaymentRepository payments;
    private final ReceiptNumberService numbers;
    private final CompanySettingsService company;
    private final BrandAssetRepository assets;
    private final ReceiptSnapshotFactory snapshots;
    private final DocumentSnapshotStore store;

    public ReceiptCreationService(PaymentRepository payments, ReceiptNumberService numbers,
            CompanySettingsService company, BrandAssetRepository assets,
            ReceiptSnapshotFactory snapshots, DocumentSnapshotStore store) {
        this.payments = payments;
        this.numbers = numbers;
        this.company = company;
        this.assets = assets;
        this.snapshots = snapshots;
        this.store = store;
    }

    public record CreatedReceipt(UUID id, String number, String renderState) {}

    CreatedReceipt createForPayment(PaymentRepository.LockedOrder order,
            UUID paymentId, UUID cashierId, Instant paidAt,
            PaymentAllocation.Split amount, boolean complete, MoneyAmount totalPaid) {
        CompanySnapshotInput settings = company.snapshotForIssue();
        LogoSnapshotInput logo = selectedLogo(settings);
        long numberValue = numbers.allocateForNewReceipt();
        String number = "R-" + String.format(Locale.ROOT, "%08d", numberValue);
        UUID receiptId = UUID.randomUUID();
        String cashierName = payments.actorDisplayName(cashierId);
        DocumentSnapshot snapshot = snapshots.create(new ReceiptSnapshotFactory.Input(
                settings, order.document(), logo, paymentId, cashierId, cashierName,
                number, paidAt, order.invoiceId(), order.invoiceNumber(),
                amount.net(), amount.vat(), amount.gross()), totalPaid, complete);

        // invoiceId is copied only from the locked payment-time order. There is
        // intentionally no later backfill path when an invoice is issued afterwards.
        store.insertReceipt(receiptId, paymentId, order.id(), order.invoiceId(),
                numberValue, cashierId, paidAt, snapshot);
        payments.enqueueReceiptRender(receiptId);
        return new CreatedReceipt(receiptId, number, "PENDING");
    }

    private LogoSnapshotInput selectedLogo(CompanySnapshotInput settings) {
        if (settings.logoAssetId() == null) return null;
        BrandAssetRepository.Asset asset = assets.find(settings.logoAssetId());
        if (asset == null || asset.version() != settings.logoVersion()) {
            throw BusinessRuleException.unavailable("RECEIPT_LOGO_MISSING",
                    "الشعار المعتمد غير متاح. لم يتم تأكيد السداد.");
        }
        return new LogoSnapshotInput(asset.id(), asset.version(),
                asset.checksum(), asset.imageData());
    }
}

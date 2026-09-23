package com.rowad.documents;

import com.rowad.catalog.BrandAssetRepository;
import com.rowad.catalog.CompanySettingsService;
import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.AuthorizationPolicy.Actor;
import com.rowad.notifications.DomainEventWriter;
import com.rowad.notifications.EventEnvelope;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.api.UtcTimestamp;
import com.rowad.shared.commands.CommandOperation;
import com.rowad.shared.commands.CommandResult;
import com.rowad.shared.commands.IdempotencyService;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** One issue-time business transaction; rendering is a separate durable job. */
@Service
public class InvoiceService {
    private final IdempotencyService commands;
    private final AuthorizationPolicy authorization;
    private final InvoiceIssueRepository repository;
    private final InvoiceNumberService numbers;
    private final CompanySettingsService company;
    private final BrandAssetRepository assets;
    private final InvoiceSnapshotFactory snapshots;
    private final DocumentSnapshotStore store;
    private final DomainEventWriter events;
    private final ObjectMapper json;
    private final Clock clock;

    public InvoiceService(IdempotencyService commands, AuthorizationPolicy authorization,
            InvoiceIssueRepository repository, InvoiceNumberService numbers,
            CompanySettingsService company, BrandAssetRepository assets,
            InvoiceSnapshotFactory snapshots, DocumentSnapshotStore store,
            DomainEventWriter events, ObjectMapper json, Clock clock) {
        this.commands = commands;
        this.authorization = authorization;
        this.repository = repository;
        this.numbers = numbers;
        this.company = company;
        this.assets = assets;
        this.snapshots = snapshots;
        this.store = store;
        this.events = events;
        this.json = json;
        this.clock = clock;
    }

    public record IssuedInvoice(UUID id, UUID orderId, String number, UUID issuedBy,
            UtcTimestamp issuedAt, String renderState, long orderVersion) {}

    public CommandResult issue(UUID orderId, String idempotencyKey) {
        return commands.execute(CommandOperation.INVOICES_ISSUE, idempotencyKey, orderId,
                Map.of(), actor -> authorization.requireInvoiceIssue(actor,
                        repository.creatorId(orderId)),
                () -> issueLocked(orderId));
    }

    private CommandResult issueLocked(UUID orderId) {
        Actor actor = authorization.currentActor();
        InvoiceIssueRepository.LockedOrder order = repository.lock(orderId);
        authorization.requireInvoiceIssue(actor, order.creatorId());
        // Payment and issuance are independent. PAID remains issuable, while a
        // REFUNDED order may retain an existing invoice but may never gain one.
        if ("REFUNDED".equals(order.status())) {
            throw BusinessRuleException.conflict("INVOICE_REFUNDED_ORDER",
                    "لا يمكن إصدار فاتورة لطلب مسترد.");
        }
        if (!"PENDING_PAYMENT".equals(order.status()) && !"PAID".equals(order.status())) {
            throw BusinessRuleException.conflict("INVOICE_ORDER_STATE",
                    "حالة الطلب لا تسمح بإصدار الفاتورة.");
        }
        if (order.invoiceId() != null) {
            InvoiceIssueRepository.Existing existing = repository.existing(order.invoiceId());
            return result(200, orderId, order.version(), existing);
        }

        // Capture only saved order values plus versioned company/asset data under this transaction.
        CompanySnapshotInput settings = company.snapshotForIssue();
        LogoSnapshotInput logo = null;
        if (settings.logoAssetId() != null) {
            BrandAssetRepository.Asset asset = assets.find(settings.logoAssetId());
            if (asset == null || asset.version() != settings.logoVersion()) {
                throw BusinessRuleException.unavailable("INVOICE_LOGO_MISSING",
                        "الشعار المعتمد غير متاح. لم تصدر الفاتورة.");
            }
            logo = new LogoSnapshotInput(asset.id(), asset.version(),
                    asset.checksum(), asset.imageData());
        }
        long numberValue = numbers.allocateForNewInvoice();
        String number = "I-" + String.format(Locale.ROOT, "%08d", numberValue);
        UUID invoiceId = UUID.randomUUID();
        // PostgreSQL timestamptz retains microseconds; keep JSON and SQL identical.
        Instant issuedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        String displayName = repository.actorDisplayName(actor.id());
        DocumentSnapshot snapshot = snapshots.create(new InvoiceSnapshotFactory.Input(settings,
                order.document(), logo, actor.id(), displayName, number, issuedAt));
        store.insertInvoice(invoiceId, orderId, numberValue, actor.id(), issuedAt, snapshot);
        repository.link(orderId, invoiceId, order.version());
        repository.enqueueRender(invoiceId);
        events.write(DomainEventWriter.Type.INVOICE_ISSUED, invoiceId, order.version() + 1,
                order.creatorId(), EventEnvelope.RecipientScope.OWNER, null, null);
        return result(201, orderId, order.version() + 1,
                new InvoiceIssueRepository.Existing(invoiceId, number, actor.id(),
                        issuedAt, "PENDING"));
    }

    private CommandResult result(int status, UUID orderId, long version,
            InvoiceIssueRepository.Existing invoice) {
        IssuedInvoice body = new IssuedInvoice(invoice.id(), orderId, invoice.number(),
                invoice.issuedBy(), new UtcTimestamp(invoice.issuedAt()),
                invoice.renderState(), version);
        return new CommandResult(status, invoice.id(), "/api/v1/invoices/" + invoice.id(),
                json.writeValueAsString(body));
    }

}

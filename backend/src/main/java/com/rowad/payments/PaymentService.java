package com.rowad.payments;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.AuthorizationPolicy.Actor;
import com.rowad.notifications.DomainEventWriter;
import com.rowad.notifications.EventEnvelope;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.api.UtcTimestamp;
import com.rowad.shared.commands.CommandOperation;
import com.rowad.shared.commands.CommandResult;
import com.rowad.shared.commands.IdempotencyService;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Confirms the saved whole-order amount and creates its immutable receipt atomically. */
@Service
public class PaymentService {
    private final IdempotencyService commands;
    private final AuthorizationPolicy authorization;
    private final PaymentRepository repository;
    private final ReceiptCreationService receipts;
    private final DomainEventWriter events;
    private final ObjectMapper json;
    private final Clock clock;

    public PaymentService(IdempotencyService commands, AuthorizationPolicy authorization,
            PaymentRepository repository, ReceiptCreationService receipts,
            DomainEventWriter events, ObjectMapper json, Clock clock) {
        this.commands = commands;
        this.authorization = authorization;
        this.repository = repository;
        this.receipts = receipts;
        this.events = events;
        this.json = json;
        this.clock = clock;
    }

    public record ConfirmedPayment(UUID id, UUID orderId, UUID confirmedBy,
            UtcTimestamp paidAt, MoneyAmount netAmount, MoneyAmount vatAmount,
            MoneyAmount grossAmount, UUID receiptId, String receiptNumber,
            String receiptRenderState, long orderVersion) {}

    public CommandResult confirm(UUID orderId, String idempotencyKey) {
        return commands.execute(CommandOperation.PAYMENTS_CONFIRM, idempotencyKey, orderId,
                Map.of(), actor -> authorization.requireGrant(actor, "payments.confirm"),
                () -> confirmLocked(orderId));
    }

    private CommandResult confirmLocked(UUID orderId) {
        Actor actor = authorization.currentActor();
        authorization.requireGrant(actor, "payments.confirm");
        PaymentRepository.LockedOrder order = repository.lock(orderId);
        if (!"PENDING_PAYMENT".equals(order.status())) {
            throw BusinessRuleException.conflict("PAYMENT_ORDER_STATE",
                    "يمكن تأكيد السداد للطلب المنتظر للسداد فقط.");
        }

        UUID paymentId = UUID.randomUUID();
        Instant paidAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        repository.insertPayment(paymentId, order, actor.id(), paidAt);
        ReceiptCreationService.CreatedReceipt receipt = receipts.createForPayment(
                order, paymentId, actor.id(), paidAt);
        repository.markPaid(order.id(), order.version());
        events.write(DomainEventWriter.Type.ORDER_PAID, order.id(), order.version() + 1,
                order.creatorId(), EventEnvelope.RecipientScope.OWNER, null, null);

        ConfirmedPayment body = new ConfirmedPayment(paymentId, order.id(), actor.id(),
                new UtcTimestamp(paidAt), order.document().netAmount(),
                order.document().vatAmount(), order.document().grossTotal(), receipt.id(),
                receipt.number(), receipt.renderState(), order.version() + 1);
        return new CommandResult(200, paymentId, "/api/v1/orders/" + order.id(),
                json.writeValueAsString(body));
    }

}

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
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Records a received installment and its immutable document atomically. */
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
            String receiptRenderState, long orderVersion, String orderStatus,
            MoneyAmount totalPaid, MoneyAmount remainingBalance) {}

    public CommandResult confirm(UUID orderId, String idempotencyKey) {
        return confirm(orderId, null, idempotencyKey);
    }

    public CommandResult confirm(UUID orderId, MoneyAmount requestedAmount, String idempotencyKey) {
        return commands.execute(CommandOperation.PAYMENTS_CONFIRM, idempotencyKey, orderId,
                requestedAmount == null ? Map.of() : Map.of("amount", requestedAmount.asJson()),
                actor -> authorization.requireGrant(actor, "payments.confirm"),
                () -> confirmLocked(orderId, requestedAmount));
    }

    private CommandResult confirmLocked(UUID orderId, MoneyAmount requestedAmount) {
        Actor actor = authorization.currentActor();
        authorization.requireGrant(actor, "payments.confirm");
        PaymentRepository.LockedOrder order = repository.lock(orderId);
        if (!"PENDING_PAYMENT".equals(order.status())
                && !"PARTIALLY_PAID".equals(order.status())) {
            throw BusinessRuleException.conflict("PAYMENT_ORDER_STATE",
                    "يمكن تسجيل السداد للطلب ذي الرصيد المتبقي فقط.");
        }

        PaymentRepository.Collected collected = repository.collected(orderId);
        BigDecimal remaining = order.document().grossTotal().value()
                .subtract(collected.gross().value());
        MoneyAmount received = requestedAmount == null ? new MoneyAmount(remaining)
                : requestedAmount;
        if (received.value().signum() <= 0 || received.value().compareTo(remaining) > 0) {
            throw BusinessRuleException.invalidInput("PAYMENT_AMOUNT_EXCEEDS_BALANCE",
                    "المبلغ المستلم يجب أن يكون أكبر من صفر ولا يتجاوز الرصيد المتبقي.");
        }
        PaymentAllocation.Split split = PaymentAllocation.allocate(
                order.document().netAmount(), order.document().vatAmount(),
                collected.net(), collected.gross(), received);
        boolean complete = received.value().compareTo(remaining) == 0;

        UUID paymentId = UUID.randomUUID();
        Instant paidAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        repository.insertPayment(paymentId, order, actor.id(), paidAt, split);
        ReceiptCreationService.CreatedReceipt receipt = receipts.createForPayment(
                order, paymentId, actor.id(), paidAt, split, complete,
                new MoneyAmount(collected.gross().value().add(received.value())));
        repository.markPayment(order.id(), order.version(), complete);
        if (complete) events.write(DomainEventWriter.Type.ORDER_PAID,
                order.id(), order.version() + 1, order.creatorId(),
                EventEnvelope.RecipientScope.OWNER, null, null);

        ConfirmedPayment body = new ConfirmedPayment(paymentId, order.id(), actor.id(),
                new UtcTimestamp(paidAt), split.net(), split.vat(), split.gross(),
                receipt.id(), receipt.number(), receipt.renderState(), order.version() + 1,
                complete ? "PAID" : "PARTIALLY_PAID",
                new MoneyAmount(collected.gross().value().add(received.value())),
                new MoneyAmount(remaining.subtract(received.value())));
        return new CommandResult(200, paymentId, "/api/v1/orders/" + order.id(),
                json.writeValueAsString(body));
    }

}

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
import com.rowad.shared.validation.ApiInputException;
import com.rowad.shared.validation.SafeText;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Records the one full accounting refund event; it does not move money. */
@Service
public class RefundService {
    private final IdempotencyService commands;
    private final AuthorizationPolicy authorization;
    private final RefundRepository repository;
    private final DomainEventWriter events;
    private final ObjectMapper json;
    private final Clock clock;

    public RefundService(IdempotencyService commands, AuthorizationPolicy authorization,
            RefundRepository repository, DomainEventWriter events,
            ObjectMapper json, Clock clock) {
        this.commands = commands;
        this.authorization = authorization;
        this.repository = repository;
        this.events = events;
        this.json = json;
        this.clock = clock;
    }

    public record ConfirmedRefund(UUID id, UUID orderId, UUID paymentId,
            UUID confirmedBy, UtcTimestamp refundedAt, String note,
            MoneyAmount netAmount, MoneyAmount vatAmount, MoneyAmount grossAmount,
            long orderVersion) {}

    public CommandResult confirm(UUID orderId, String rawNote, String idempotencyKey) {
        String note = normalizeNote(rawNote);
        Map<String, ?> request = note == null ? Map.of() : Map.of("note", note);
        return commands.execute(CommandOperation.REFUNDS_CONFIRM, idempotencyKey,
                orderId, request, authorization::requireRefundConfirmation,
                () -> confirmLocked(orderId, note));
    }

    private CommandResult confirmLocked(UUID orderId, String note) {
        Actor actor = authorization.currentActor();
        authorization.requireRefundConfirmation(actor);
        RefundRepository.LockedOrder order = repository.lock(orderId);
        if (!"PAID".equals(order.status())) {
            throw BusinessRuleException.conflict("REFUND_ORDER_STATE",
                    "يمكن تسجيل الاسترداد الكامل لطلب مسدد فقط.");
        }
        if (order.payment() == null) {
            throw BusinessRuleException.conflict("REFUND_PAYMENT_MISSING",
                    "تعذر العثور على سجل السداد الأصلي لهذا الطلب.");
        }

        UUID refundId = UUID.randomUUID();
        Instant refundedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        repository.insertRefund(refundId, order, actor.id(), refundedAt, note);
        repository.markRefunded(order.id(), order.version());
        events.write(DomainEventWriter.Type.ORDER_REFUNDED, order.id(),
                order.version() + 1, order.creatorId(),
                EventEnvelope.RecipientScope.OWNER, null, null);

        RefundRepository.OriginalPayment payment = order.payment();
        ConfirmedRefund body = new ConfirmedRefund(refundId, order.id(), payment.id(),
                actor.id(), new UtcTimestamp(refundedAt), note, payment.netAmount(),
                payment.vatAmount(), payment.grossAmount(), order.version() + 1);
        return new CommandResult(200, refundId, "/api/v1/orders/" + order.id(),
                json.writeValueAsString(body));
    }

    private static String normalizeNote(String value) {
        if (value == null) return null;
        String result = value.strip();
        if (result.isEmpty()) return null;
        if (result.codePointCount(0, result.length()) > 1000 || !SafeText.isSafe(result)) {
            throw ApiInputException.invalid("INVALID_REFUND_NOTE",
                    "ملاحظة الاسترداد طويلة جداً أو تحتوي محارف غير آمنة.");
        }
        return result;
    }
}

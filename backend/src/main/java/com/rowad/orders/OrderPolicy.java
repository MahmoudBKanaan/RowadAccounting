package com.rowad.orders;

import com.rowad.identity.AuthorizationPolicy.Actor;
import com.rowad.identity.PolicyDecision;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Eligibility shared by action hints and commands, rechecked after locking the order in a transaction. */
@Component
public class OrderPolicy {
    public enum Action { UPDATE, DELETE }
    public record Facts(UUID id, UUID createdBy, OrderStatus status, UUID invoiceId, long version) {
        public static Facts of(SalesOrder order) {
            return new Facts(order.getId(), order.getCreatedBy(), order.getStatus(),
                    order.getInvoiceId(), order.getVersion());
        }
    }

    public List<PolicyDecision> availableActions(Actor actor, Facts order) {
        return List.of(decide(actor, order, Action.UPDATE, order.version()),
                decide(actor, order, Action.DELETE, order.version()));
    }

    public PolicyDecision decide(Actor actor, Facts order, Action action, long expectedVersion) {
        String name = action.name();
        String grant = action == Action.UPDATE ? "orders.update.own" : "orders.delete.own";
        if (!actor.has(grant) || !actor.id().equals(order.createdBy())) {
            return PolicyDecision.forbidden(name, "لا تملك صلاحية تعديل هذا الطلب أو حذفه.");
        }
        if (order.status() != OrderStatus.PENDING_PAYMENT) {
            return PolicyDecision.conflict(name, "لا يمكن تعديل طلب مدفوع أو مسترد.");
        }
        if (order.invoiceId() != null) {
            return PolicyDecision.conflict(name, "لا يمكن تعديل الطلب أو حذفه بعد إصدار الفاتورة.");
        }
        if (order.version() != expectedVersion) {
            return PolicyDecision.conflict(name, "تغير الطلب منذ فتحه. حدّث الصفحة وحاول مجدداً.");
        }
        return PolicyDecision.allowed(name);
    }

    public void require(Actor actor, Facts lockedOrder, Action action, long expectedVersion) {
        decide(actor, lockedOrder, action, expectedVersion).enforce();
    }
}

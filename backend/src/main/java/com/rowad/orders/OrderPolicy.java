package com.rowad.orders;

import com.rowad.identity.AuthorizationPolicy.Actor;
import com.rowad.identity.PolicyDecision;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Eligibility shared by action hints and commands, rechecked after locking the order in a transaction. */
@Component
public class OrderPolicy {
    private final JdbcTemplate jdbc;

    public OrderPolicy(JdbcTemplate jdbc) { this.jdbc = jdbc; }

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

    /** A list query can supply its own linked-line snapshot to avoid one lookup per row. */
    public List<PolicyDecision> availableActions(Actor actor, Facts order, boolean linked) {
        return List.of(decide(actor, order, Action.UPDATE, order.version(), linked),
                decide(actor, order, Action.DELETE, order.version(), linked));
    }

    /** List projections include both eligibility facts, so they need no per-row SQL. */
    public List<PolicyDecision> availableActions(Actor actor, Facts order,
            boolean linked, boolean reviewed) {
        return List.of(decide(actor, order, Action.UPDATE, order.version(), linked, reviewed),
                decide(actor, order, Action.DELETE, order.version(), linked, reviewed));
    }

    public PolicyDecision decide(Actor actor, Facts order, Action action, long expectedVersion) {
        return decide(actor, order, action, expectedVersion, null);
    }

    private PolicyDecision decide(Actor actor, Facts order, Action action,
            long expectedVersion, Boolean linkedSnapshot) {
        return decide(actor, order, action, expectedVersion, linkedSnapshot, null);
    }

    private PolicyDecision decide(Actor actor, Facts order, Action action,
            long expectedVersion, Boolean linkedSnapshot, Boolean reviewedSnapshot) {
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
        Boolean linked = linkedSnapshot == null ? jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM task_order_line_claim claim "
                        + "JOIN order_line line ON line.id=claim.order_line_id WHERE line.order_id=?)",
                Boolean.class, order.id()) : linkedSnapshot;
        if (Boolean.TRUE.equals(linked)) {
            return PolicyDecision.conflict(name,
                    "لا يمكن تعديل الطلب أو حذفه بعد ربط أحد بنوده بمهمة إنتاج.");
        }
        Boolean reviewed = reviewedSnapshot == null && action == Action.DELETE
                ? jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM order_review_event WHERE order_id=?)",
                        Boolean.class, order.id()) : reviewedSnapshot;
        if (action == Action.DELETE && Boolean.TRUE.equals(reviewed)) {
            return PolicyDecision.conflict(name,
                    "لا يمكن حذف طلب له سجل مراجعة أسعار؛ احتفظ به لأغراض التدقيق.");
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

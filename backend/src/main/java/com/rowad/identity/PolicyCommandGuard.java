package com.rowad.identity;

import com.rowad.operations.BusinessRuleException;
import com.rowad.orders.OrderPolicy;
import com.rowad.orders.OrderStatus;
import com.rowad.tasks.TaskPolicy;
import com.rowad.tasks.TaskStatus;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Command services call this inside their transaction before changing a locked record. */
@Service
public class PolicyCommandGuard {
    private final JdbcTemplate jdbc;
    private final AuthorizationPolicy authorization;
    private final OrderPolicy orders;
    private final TaskPolicy tasks;

    public PolicyCommandGuard(JdbcTemplate jdbc, AuthorizationPolicy authorization,
            OrderPolicy orders, TaskPolicy tasks) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.orders = orders;
        this.tasks = tasks;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public OrderPolicy.Facts requireOrder(UUID id, OrderPolicy.Action action, long expectedVersion) {
        AuthorizationPolicy.Actor actor = authorization.currentActor();
        List<OrderPolicy.Facts> found = jdbc.query(
                "SELECT id, created_by, status, invoice_id, version FROM sales_order "
                + "WHERE id = ? FOR UPDATE",
                (row, index) -> new OrderPolicy.Facts(row.getObject("id", UUID.class),
                        row.getObject("created_by", UUID.class),
                        OrderStatus.valueOf(row.getString("status")),
                        row.getObject("invoice_id", UUID.class), row.getLong("version")), id);
        if (found.isEmpty()) throw notFound();
        orders.require(actor, found.getFirst(), action, expectedVersion);
        return found.getFirst();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public TaskPolicy.Facts requireTask(UUID id, TaskPolicy.Action action, long expectedVersion) {
        return checkTask(id, action, expectedVersion, true);
    }

    /** An early read only; the command must still call requireTask before committing. */
    public TaskPolicy.Facts checkTaskBeforePreparation(UUID id, TaskPolicy.Action action,
            long expectedVersion) {
        return checkTask(id, action, expectedVersion, false);
    }

    private TaskPolicy.Facts checkTask(UUID id, TaskPolicy.Action action,
            long expectedVersion, boolean lock) {
        AuthorizationPolicy.Actor actor = authorization.currentActor();
        List<TaskPolicy.Facts> found = jdbc.query(
                "SELECT id, created_by, status, assigned_technician_id, version "
                + "FROM production_task WHERE id = ?" + (lock ? " FOR UPDATE" : ""),
                (row, index) -> new TaskPolicy.Facts(row.getObject("id", UUID.class),
                        row.getObject("created_by", UUID.class),
                        TaskStatus.valueOf(row.getString("status")),
                        row.getObject("assigned_technician_id", UUID.class), row.getLong("version")), id);
        if (found.isEmpty()) throw notFound();
        tasks.require(actor, found.getFirst(), action, expectedVersion);
        return found.getFirst();
    }

    private static BusinessRuleException notFound() {
        return BusinessRuleException.notFound("NOT_FOUND", "لم يتم العثور على المورد المطلوب.");
    }
}

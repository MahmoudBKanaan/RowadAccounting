package com.rowad.shared.concurrency;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.operations.BusinessRuleException;
import com.rowad.orders.OrderPolicy;
import com.rowad.orders.OrderStatus;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Reusable row lock for invoice, payment and refund services; caller supplies action authorization. */
@Component
public class OrderRowLock {
    private final JdbcTemplate jdbc;
    private final AuthorizationPolicy authorization;

    public OrderRowLock(JdbcTemplate jdbc, AuthorizationPolicy authorization) {
        this.jdbc = jdbc;
        this.authorization = authorization;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public OrderPolicy.Facts lock(UUID orderId,
            BiConsumer<AuthorizationPolicy.Actor, OrderPolicy.Facts> authorizeLockedOrder) {
        AuthorizationPolicy.Actor actor = authorization.currentActor();
        List<OrderPolicy.Facts> rows = jdbc.query(
                "SELECT id, created_by, status, invoice_id, version FROM sales_order "
                + "WHERE id = ? FOR UPDATE",
                (row, index) -> new OrderPolicy.Facts(row.getObject("id", UUID.class),
                        row.getObject("created_by", UUID.class),
                        OrderStatus.valueOf(row.getString("status")),
                        row.getObject("invoice_id", UUID.class), row.getLong("version")), orderId);
        if (rows.isEmpty()) {
            throw BusinessRuleException.notFound("NOT_FOUND", "لم يتم العثور على المورد المطلوب.");
        }
        OrderPolicy.Facts locked = rows.getFirst();
        authorizeLockedOrder.accept(actor, locked);
        return locked;
    }
}

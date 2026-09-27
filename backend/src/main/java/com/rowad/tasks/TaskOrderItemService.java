package com.rowad.tasks;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.api.QuantityAmount;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Order line identity and commercial/specification values are always read from saved lines. */
@Service
public class TaskOrderItemService {
    public record OrderChoice(UUID id, String number, String customerName,
            long availableItems, String itemNames) {}
    public record Item(UUID orderId, String orderNumber, UUID orderLineId, int position,
            String nameAr, String unit, QuantityAmount quantity, int itemCount,
            BigDecimal lengthCm, BigDecimal widthCm, String selectedOptionLabels,
            String note, MoneyAmount grossAmount, boolean available) {}

    private static final String FIELDS = "SELECT o.id AS order_id,o.created_by AS order_creator,"
            + "o.number_value,l.id AS line_id,"
            + "l.position,l.name_snapshot,l.unit_snapshot,l.quantity,l.item_count,"
            + "l.length_cm,l.width_cm,l.selected_option_labels,l.note,"
            + "l.gross_after_discount,claim.first_task_id AS claimed_task "
            + "FROM order_line l JOIN sales_order o ON o.id=l.order_id "
            + "LEFT JOIN task_order_line_claim claim ON claim.order_line_id=l.id "
            + "LEFT JOIN task_order_line link ON link.order_line_id=l.id ";

    private final JdbcTemplate jdbc;
    private final AuthorizationPolicy authorization;

    public TaskOrderItemService(JdbcTemplate jdbc, AuthorizationPolicy authorization) {
        this.jdbc = jdbc;
        this.authorization = authorization;
    }

    @Transactional(readOnly = true)
    public List<OrderChoice> eligibleOrders(String rawSearch) {
        var actor = authorization.currentActor();
        authorization.requireGrant(actor, "tasks.create");
        String search = rawSearch == null ? "" : rawSearch.strip();
        if (search.length() > 100) throw BusinessRuleException.invalidInput(
                "TASK_ORDER_SEARCH_INVALID", "عبارة البحث طويلة جداً.");
        String pattern = "%" + search.replace("\\", "\\\\").replace("%", "\\%")
                .replace("_", "\\_") + "%";
        return jdbc.query("SELECT o.id,o.number_value,o.customer_name,count(l.id),"
                + "string_agg(l.name_snapshot, '، ' ORDER BY l.position) "
                + "FROM sales_order o JOIN order_line l ON l.order_id=o.id "
                + "LEFT JOIN task_order_line_claim claim ON claim.order_line_id=l.id "
                + "WHERE o.created_by=? AND o.status<>'REFUNDED' AND claim.first_task_id IS NULL "
                + "AND (lpad(o.number_value::text,8,'0') LIKE ? ESCAPE '\\' "
                + "OR o.customer_name ILIKE ? ESCAPE '\\') "
                + "GROUP BY o.id ORDER BY o.created_at DESC,o.id DESC",
                (row, index) -> new OrderChoice(row.getObject(1, UUID.class),
                        "%08d".formatted(row.getLong(2)), row.getString(3), row.getLong(4),
                        row.getString(5)),
                actor.id(), pattern, pattern);
    }

    @Transactional(readOnly = true)
    public List<Item> availableForOrder(UUID orderId) {
        var actor = authorization.currentActor();
        authorization.requireGrant(actor, "tasks.create");
        List<String> orders = jdbc.query("SELECT status FROM sales_order WHERE id=? "
                + "AND created_by=?", (row, index) -> row.getString(1), orderId, actor.id());
        if (orders.isEmpty()) throw BusinessRuleException.notFound("TASK_ORDER_NOT_FOUND",
                "الطلب غير متاح لهذا المستخدم.");
        if (orders.getFirst().equals("REFUNDED")) throw BusinessRuleException.conflict(
                "TASK_ORDER_REFUNDED", "لا يمكن إنشاء مهمة لطلب مسترد.");
        boolean financial = actor.has("orders.read.all") || actor.has("orders.read.own");
        return jdbc.query(FIELDS + "WHERE o.id=? AND o.created_by=? ORDER BY l.position",
                (row, index) -> item(row, financial), orderId, actor.id());
    }

    @Transactional(readOnly = true)
    public List<Item> forTask(UUID taskId) {
        var actor = authorization.currentActor();
        boolean financial = actor.has("orders.read.all");
        return jdbc.query(FIELDS + "JOIN production_task t ON t.id=link.task_id "
                + "WHERE t.id=? ORDER BY link.position", (row, index) ->
                item(row, financial || actor.has("orders.read.own")
                        && actor.id().equals(row.getObject("order_creator", UUID.class))),
                taskId);
    }

    private static Item item(ResultSet row, boolean financial) throws SQLException {
        BigDecimal amount = row.getBigDecimal("gross_after_discount");
        return new Item(row.getObject("order_id", UUID.class),
                "%08d".formatted(row.getLong("number_value")),
                row.getObject("line_id", UUID.class), row.getInt("position"),
                row.getString("name_snapshot"), row.getString("unit_snapshot"),
                new QuantityAmount(row.getBigDecimal("quantity")), row.getInt("item_count"),
                row.getBigDecimal("length_cm"), row.getBigDecimal("width_cm"),
                row.getString("selected_option_labels"), row.getString("note"),
                financial ? new MoneyAmount(amount) : null,
                row.getObject("claimed_task", UUID.class) == null);
    }
}

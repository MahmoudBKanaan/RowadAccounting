package com.rowad.identity;

import com.rowad.identity.AuthorizationPolicy.Actor;
import com.rowad.identity.AuthorizationPolicy.ReadScope;
import com.rowad.operations.BusinessRuleException;
import com.rowad.orders.OrderPolicy;
import com.rowad.orders.OrderStatus;
import com.rowad.shared.api.ApiPage;
import com.rowad.shared.validation.OrderListQuery;
import com.rowad.shared.validation.PageQuery;
import com.rowad.tasks.TaskPolicy;
import com.rowad.tasks.TaskStatus;
import com.rowad.tasks.files.TaskItemFilename;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** SQL-level own/all predicates: inaccessible UUIDs never load unrestricted rows into the caller. */
@Service
@Transactional(readOnly = true)
public class ScopedReadService {
    private final AuthorizationPolicy authorization;
    private final NamedParameterJdbcTemplate sql;

    public ScopedReadService(AuthorizationPolicy authorization, NamedParameterJdbcTemplate sql) {
        this.authorization = authorization;
        this.sql = sql;
    }

    private static final RowMapper<OrderPolicy.Facts> ORDER = (row, index) -> new OrderPolicy.Facts(
            row.getObject("id", UUID.class), row.getObject("created_by", UUID.class),
            OrderStatus.valueOf(row.getString("status")), row.getObject("invoice_id", UUID.class),
            row.getLong("version"));
    private static final RowMapper<TaskPolicy.Facts> TASK = (row, index) -> new TaskPolicy.Facts(
            row.getObject("id", UUID.class), row.getObject("created_by", UUID.class),
            TaskStatus.valueOf(row.getString("status")),
            row.getObject("assigned_technician_id", UUID.class), row.getLong("version"));

    private static String predicate(ReadScope scope, String alias) {
        return scope == ReadScope.OWN ? " AND " + alias + ".created_by = :actorId" : "";
    }

    private static MapSqlParameterSource actorParams(Actor actor) {
        return new MapSqlParameterSource("actorId", actor.id());
    }

    private static BusinessRuleException inaccessible() {
        return BusinessRuleException.notFound("NOT_FOUND", "لم يتم العثور على المورد المطلوب.");
    }

    public OrderPolicy.Facts order(UUID id) {
        Actor actor = authorization.currentActor();
        ReadScope scope = authorization.orderReadScope(actor);
        List<OrderPolicy.Facts> found = sql.query(
                "SELECT o.id, o.created_by, o.status, o.invoice_id, o.version "
                + "FROM sales_order o WHERE o.id = :id" + predicate(scope, "o"),
                actorParams(actor).addValue("id", id), ORDER);
        if (found.isEmpty()) throw inaccessible();
        return found.getFirst();
    }

    public ApiPage<OrderPolicy.Facts> orders(OrderListQuery filter) {
        Actor actor = authorization.currentActor();
        ReadScope scope = authorization.orderReadScope(actor);
        MapSqlParameterSource params = filter.bindings().addValue("actorId", actor.id());
        StringBuilder where = new StringBuilder(" WHERE 1=1").append(predicate(scope, "o"));
        if (filter.status() != null) where.append(" AND o.status = :statusFilter");
        if (filter.customerPhone() != null) where.append(" AND o.customer_phone = :phoneFilter");
        if (filter.createdFrom() != null) where.append(" AND o.created_at >= :createdFrom");
        if (filter.createdTo() != null) where.append(" AND o.created_at < :createdTo");
        if (filter.creatorId() != null) where.append(" AND o.created_by = :creatorFilter");
        if (filter.itemId() != null) where.append(" AND EXISTS (SELECT 1 FROM order_line l "
                + "WHERE l.order_id = o.id AND l.catalog_item_id = :itemFilter)");
        if ("ISSUED".equals(filter.issueState())) where.append(" AND o.invoice_id IS NOT NULL");
        if ("UNISSUED".equals(filter.issueState())) where.append(" AND o.invoice_id IS NULL");
        if (filter.page().search() != null) {
            where.append(" AND (o.customer_name ILIKE :searchPattern "
                    + "OR lpad(o.number_value::text, 8, '0') LIKE :searchPattern "
                    + "OR o.customer_phone LIKE :searchPhonePattern)");
        }
        long total = sql.queryForObject("SELECT count(*) FROM sales_order o" + where,
                params, Long.class);
        String ordering = "o." + filter.page().sortField().sqlColumn() + " "
                + filter.page().direction().name() + ", o.id " + filter.page().direction().name();
        List<OrderPolicy.Facts> rows = sql.query(
                "SELECT o.id, o.created_by, o.status, o.invoice_id, o.version FROM sales_order o"
                + where + " ORDER BY " + ordering + " LIMIT :limit OFFSET :offset", params, ORDER);
        return new ApiPage<>(rows, filter.page().page(), filter.page().size(), total);
    }

    public TaskPolicy.Facts task(UUID id) {
        Actor actor = authorization.currentActor();
        ReadScope scope = authorization.taskReadScope(actor);
        List<TaskPolicy.Facts> found = sql.query(
                "SELECT t.id, t.created_by, t.status, t.assigned_technician_id, t.version "
                + "FROM production_task t WHERE t.id = :id" + predicate(scope, "t"),
                actorParams(actor).addValue("id", id), TASK);
        if (found.isEmpty()) throw inaccessible();
        return found.getFirst();
    }

    public ApiPage<TaskPolicy.Facts> tasks(PageQuery page) {
        Actor actor = authorization.currentActor();
        ReadScope scope = authorization.taskReadScope(actor);
        MapSqlParameterSource params = actorParams(actor)
                .addValue("limit", page.size()).addValue("offset", (long) page.page() * page.size());
        String where = " WHERE 1=1" + predicate(scope, "t");
        if (page.search() != null) {
            where += " AND (t.title ILIKE :searchPattern OR t.display_number LIKE :searchPattern)";
            params.addValue("searchPattern", page.searchLikeParameter());
        }
        long total = sql.queryForObject("SELECT count(*) FROM production_task t" + where,
                params, Long.class);
        String ordering = "t." + page.sortField().sqlColumn() + " " + page.direction().name()
                + ", t.id " + page.direction().name();
        List<TaskPolicy.Facts> rows = sql.query(
                "SELECT t.id, t.created_by, t.status, t.assigned_technician_id, t.version "
                + "FROM production_task t" + where + " ORDER BY " + ordering
                + " LIMIT :limit OFFSET :offset", params, TASK);
        return new ApiPage<>(rows, page.page(), page.size(), total);
    }

    public record FileReference(UUID fileId, UUID taskId, UUID storageKey,
            String originalName, String downloadName, long byteSize,
            String mimeClassification, String sha256) {}

    /** File IDs are opaque; every lookup joins its parent and applies task read scope in SQL. */
    public FileReference taskFile(UUID fileId) {
        return findTaskFile(null, fileId);
    }

    public FileReference taskFile(UUID taskId, UUID fileId) {
        return findTaskFile(taskId, fileId);
    }

    private FileReference findTaskFile(UUID taskId, UUID fileId) {
        Actor actor = authorization.currentActor();
        ReadScope scope = authorization.taskReadScope(actor);
        List<FileReference> found = sql.query(
                "SELECT f.id, t.id AS task_id, f.storage_key, f.original_name, f.byte_size, "
                + "f.mime_classification, f.sha256, a.order_line_id, "
                + "l.name_snapshot, l.width_cm, l.length_cm "
                + "FROM task_attachment a JOIN production_task t ON t.id = a.task_id "
                + "JOIN file_object f ON f.id = a.file_id "
                + "LEFT JOIN order_line l ON l.id = a.order_line_id "
                + "WHERE f.id = :fileId AND f.purged_at IS NULL "
                + "AND f.task_expires_at > clock_timestamp()"
                + (taskId == null ? "" : " AND t.id = :taskId")
                + predicate(scope, "t") + " ORDER BY t.id LIMIT 1",
                actorParams(actor).addValue("taskId", taskId).addValue("fileId", fileId),
                (row, index) -> new FileReference(row.getObject("id", UUID.class),
                        row.getObject("task_id", UUID.class), row.getObject("storage_key", UUID.class),
                        row.getString("original_name"), row.getObject("order_line_id") == null
                                ? row.getString("original_name")
                                : TaskItemFilename.forItem(row.getString("name_snapshot"),
                                        row.getBigDecimal("width_cm"),
                                        row.getBigDecimal("length_cm"),
                                        row.getString("original_name")),
                        row.getLong("byte_size"),
                        row.getString("mime_classification"), row.getString("sha256")));
        if (found.isEmpty()) throw inaccessible();
        return found.getFirst();
    }

    public record DocumentReference(UUID id, UUID orderId) {}

    public DocumentReference invoice(UUID orderId, UUID invoiceId) {
        return document("invoice", orderId, invoiceId);
    }

    public DocumentReference receipt(UUID orderId, UUID receiptId) {
        return document("receipt", orderId, receiptId);
    }

    private DocumentReference document(String table, UUID orderId, UUID documentId) {
        Actor actor = authorization.currentActor();
        ReadScope scope = authorization.documentReadScope(actor);
        // `table` comes only from the two fixed methods above, never from a request.
        List<DocumentReference> found = sql.query(
                "SELECT d.id, d.order_id FROM " + table + " d "
                + "JOIN sales_order o ON o.id = d.order_id "
                + "WHERE o.id = :orderId AND d.id = :documentId" + predicate(scope, "o"),
                actorParams(actor).addValue("orderId", orderId).addValue("documentId", documentId),
                (row, index) -> new DocumentReference(row.getObject("id", UUID.class),
                        row.getObject("order_id", UUID.class)));
        if (found.isEmpty()) throw inaccessible();
        return found.getFirst();
    }
}

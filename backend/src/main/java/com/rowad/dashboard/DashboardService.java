package com.rowad.dashboard;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.AuthorizationPolicy.Actor;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Computes only aggregates the current actor can read; saved choices never grant data access. */
@Service
public class DashboardService {
    private static final ZoneId RIYADH = ZoneId.of("Asia/Riyadh");

    private enum Group { ORDERS, TASKS }
    private enum Metric {
        ORDERS_TOTAL("إجمالي الطلبات", "كل الطلبات المسموح لك بعرضها.", "COUNT", Group.ORDERS),
        ORDERS_PENDING("الطلبات بانتظار السداد", "طلبات لم يُؤكد سدادها.", "COUNT", Group.ORDERS),
        ORDERS_PAID("الطلبات المدفوعة", "طلبات حالتها الحالية مدفوعة.", "COUNT", Group.ORDERS),
        ORDERS_REFUNDED("الطلبات المستردة", "طلبات سُجل لها استرداد كامل.", "COUNT", Group.ORDERS),
        ORDERS_THIS_MONTH("طلبات هذا الشهر", "طلبات أُنشئت منذ أول الشهر بتوقيت الرياض.", "COUNT", Group.ORDERS),
        SALES_THIS_MONTH_COUNT("عدد المبيعات هذا الشهر", "طلبات أُنشئت وسُددت منذ أول الشهر، باستثناء المستردة.", "COUNT", Group.ORDERS),
        SALES_THIS_MONTH_AMOUNT("قيمة المبيعات هذا الشهر", "إجمالي قيمة الطلبات المنشأة والمسـددة منذ أول الشهر، باستثناء المستردة.", "SAR", Group.ORDERS),
        TASKS_TOTAL("إجمالي المهام", "كل المهام المسموح لك بعرضها.", "COUNT", Group.TASKS),
        TASKS_CREATED("المهام الجديدة", "مهام لم يبدأ تنفيذها.", "COUNT", Group.TASKS),
        TASKS_IN_PROGRESS("المهام قيد التنفيذ", "مهام بدأ العمل عليها.", "COUNT", Group.TASKS),
        TASKS_COMPLETED("المهام المكتملة", "مهام أُكمل تنفيذها.", "COUNT", Group.TASKS),
        TASKS_FAILED("المهام الفاشلة", "مهام سُجل فشلها.", "COUNT", Group.TASKS),
        TASKS_DUE_TODAY("المهام المستحقة اليوم", "مهام مفتوحة ينتهي موعدها اليوم بتوقيت الرياض.", "COUNT", Group.TASKS),
        TASKS_OVERDUE("المهام المتأخرة", "مهام مفتوحة تجاوزت موعد التسليم.", "COUNT", Group.TASKS),
        TASKS_COMPLETED_THIS_MONTH("المهام المكتملة هذا الشهر", "مهام اكتملت منذ أول الشهر بتوقيت الرياض.", "COUNT", Group.TASKS);

        final String label;
        final String description;
        final String unit;
        final Group group;
        Metric(String label, String description, String unit, Group group) {
            this.label = label; this.description = description; this.unit = unit; this.group = group;
        }
    }

    private static final List<Metric> DEFAULT_ORDER = List.of(
            Metric.ORDERS_TOTAL, Metric.ORDERS_PENDING, Metric.TASKS_TOTAL,
            Metric.TASKS_COMPLETED, Metric.SALES_THIS_MONTH_COUNT,
            Metric.SALES_THIS_MONTH_AMOUNT, Metric.TASKS_OVERDUE,
            Metric.ORDERS_PAID, Metric.TASKS_IN_PROGRESS, Metric.ORDERS_THIS_MONTH,
            Metric.TASKS_CREATED, Metric.TASKS_DUE_TODAY, Metric.TASKS_FAILED,
            Metric.ORDERS_REFUNDED, Metric.TASKS_COMPLETED_THIS_MONTH);

    public record MetricValue(String key, String label, String description, String unit,
            String scope, String value) {}
    public record View(List<MetricValue> availableMetrics, List<String> selectedKeys,
            long preferencesVersion) {}
    public record Selection(List<String> metricKeys) {}
    private record Preference(List<String> keys, long version) {}
    private record OrderValues(long total, long pending, long paid, long refunded,
            long thisMonth, long salesCount, BigDecimal salesAmount) {}
    private record TaskValues(long total, long created, long inProgress, long completed,
            long failed, long dueToday, long overdue, long completedThisMonth) {}

    private final JdbcTemplate jdbc;
    private final AuthorizationPolicy authorization;
    private final BusinessMutationInterceptor mutations;
    private final ObjectMapper json;
    private final Clock clock;

    public DashboardService(JdbcTemplate jdbc, AuthorizationPolicy authorization,
            BusinessMutationInterceptor mutations, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc; this.authorization = authorization; this.mutations = mutations;
        this.json = json; this.clock = clock;
    }

    @Transactional(readOnly = true)
    public View read() { return view(authorization.currentActor()); }

    @Transactional
    public View update(long expectedVersion, Selection selection) {
        Actor actor = authorization.currentActor();
        mutations.admit();
        List<Metric> available = available(actor);
        List<String> keys = selection == null ? null : selection.metricKeys();
        if (available.size() < 6 || keys == null || keys.size() != 6
                || new HashSet<>(keys).size() != 6
                || keys.stream().anyMatch(key -> key == null || available.stream()
                        .noneMatch(metric -> metric.name().equals(key)))) {
            throw BusinessRuleException.invalidInput("DASHBOARD_SELECTION_INVALID",
                    "اختر ستة مؤشرات مختلفة من البيانات المسموح لك بعرضها.");
        }
        // Lock the principal row even before their first preference exists. This serializes
        // concurrent initial saves, so If-Match cannot lose a selection silently.
        jdbc.queryForObject("SELECT id FROM app_user WHERE id=? FOR UPDATE", UUID.class, actor.id());
        Preference current = preference(actor.id());
        if (current.version() != expectedVersion) throw BusinessRuleException.conflict(
                "DASHBOARD_PREFERENCES_STALE", "تغير اختيار المؤشرات. حدّث الصفحة وحاول مجدداً.");
        String encoded = json.writeValueAsString(keys);
        if (current.version() == 0 && current.keys().isEmpty()) {
            jdbc.update("INSERT INTO user_dashboard_preference(user_id,metric_keys,version) "
                    + "VALUES (?,?::jsonb,1)", actor.id(), encoded);
        } else {
            jdbc.update("UPDATE user_dashboard_preference SET metric_keys=?::jsonb,"
                    + "version=version+1 WHERE user_id=?", encoded, actor.id());
        }
        return view(actor);
    }

    private View view(Actor actor) {
        List<Metric> available = available(actor);
        Instant now = clock.instant();
        var today = now.atZone(RIYADH).toLocalDate();
        Instant monthStart = today.withDayOfMonth(1).atStartOfDay(RIYADH).toInstant();
        Instant dayStart = today.atStartOfDay(RIYADH).toInstant();
        Instant tomorrow = today.plusDays(1).atStartOfDay(RIYADH).toInstant();
        Map<Metric, String> values = new EnumMap<>(Metric.class);
        if (canReadOrders(actor)) {
            OrderValues orders = orders(actor, monthStart, now);
            values.put(Metric.ORDERS_TOTAL, Long.toString(orders.total()));
            values.put(Metric.ORDERS_PENDING, Long.toString(orders.pending()));
            values.put(Metric.ORDERS_PAID, Long.toString(orders.paid()));
            values.put(Metric.ORDERS_REFUNDED, Long.toString(orders.refunded()));
            values.put(Metric.ORDERS_THIS_MONTH, Long.toString(orders.thisMonth()));
            values.put(Metric.SALES_THIS_MONTH_COUNT, Long.toString(orders.salesCount()));
            values.put(Metric.SALES_THIS_MONTH_AMOUNT, orders.salesAmount().setScale(2).toPlainString());
        }
        if (canReadTasks(actor)) {
            TaskValues tasks = tasks(actor, monthStart, dayStart, tomorrow, now);
            values.put(Metric.TASKS_TOTAL, Long.toString(tasks.total()));
            values.put(Metric.TASKS_CREATED, Long.toString(tasks.created()));
            values.put(Metric.TASKS_IN_PROGRESS, Long.toString(tasks.inProgress()));
            values.put(Metric.TASKS_COMPLETED, Long.toString(tasks.completed()));
            values.put(Metric.TASKS_FAILED, Long.toString(tasks.failed()));
            values.put(Metric.TASKS_DUE_TODAY, Long.toString(tasks.dueToday()));
            values.put(Metric.TASKS_OVERDUE, Long.toString(tasks.overdue()));
            values.put(Metric.TASKS_COMPLETED_THIS_MONTH, Long.toString(tasks.completedThisMonth()));
        }
        List<MetricValue> metrics = available.stream().map(metric -> new MetricValue(
                metric.name(), metric.label, metric.description, metric.unit,
                metric.group == Group.ORDERS ? scope(actor, true) : scope(actor, false),
                values.get(metric))).toList();
        Preference saved = preference(actor.id());
        List<String> selected = new ArrayList<>();
        Set<String> allowed = values.keySet().stream().map(Enum::name).collect(
                java.util.stream.Collectors.toSet());
        for (String key : saved.keys()) if (allowed.contains(key) && !selected.contains(key)) {
            selected.add(key);
        }
        for (Metric metric : DEFAULT_ORDER) {
            if (selected.size() >= Math.min(6, available.size())) break;
            if (allowed.contains(metric.name()) && !selected.contains(metric.name())) {
                selected.add(metric.name());
            }
        }
        return new View(metrics, List.copyOf(selected), saved.version());
    }

    private List<Metric> available(Actor actor) {
        return Arrays.stream(Metric.values()).filter(metric -> metric.group == Group.ORDERS
                ? canReadOrders(actor) : canReadTasks(actor)).toList();
    }

    private boolean canReadOrders(Actor actor) {
        return actor.has("orders.read.all") || actor.has("orders.read.own");
    }
    private boolean canReadTasks(Actor actor) {
        return actor.has("tasks.read.all") || actor.has("tasks.read.own");
    }
    private String scope(Actor actor, boolean orders) {
        return actor.has(orders ? "orders.read.all" : "tasks.read.all") ? "ALL" : "OWN";
    }

    private OrderValues orders(Actor actor, Instant monthStart, Instant now) {
        String where = actor.has("orders.read.all") ? "" : " WHERE o.created_by=?";
        String sql = "SELECT count(*),"
                + "count(*) FILTER (WHERE o.status IN ('PENDING_PAYMENT','PARTIALLY_PAID')) ,"
                + "count(*) FILTER (WHERE o.status='PAID'),"
                + "count(*) FILTER (WHERE o.status='REFUNDED'),"
                + "count(*) FILTER (WHERE o.created_at>=? AND o.created_at<=?),"
                + "count(*) FILTER (WHERE o.status='PAID' AND o.created_at>=? "
                + "AND o.created_at<=? AND p.paid_at>=? AND p.paid_at<=?),"
                + "coalesce(sum(o.gross_total) FILTER (WHERE o.status='PAID' "
                + "AND o.created_at>=? AND o.created_at<=? AND p.paid_at>=? "
                + "AND p.paid_at<=?),0) "
                + "FROM sales_order o LEFT JOIN LATERAL (SELECT max(paid_at) AS paid_at "
                + "FROM order_payment WHERE order_id=o.id) p ON true" + where;
        List<Object> args = new ArrayList<>(List.of(Timestamp.from(monthStart), Timestamp.from(now),
                Timestamp.from(monthStart), Timestamp.from(now), Timestamp.from(monthStart),
                Timestamp.from(now), Timestamp.from(monthStart), Timestamp.from(now),
                Timestamp.from(monthStart), Timestamp.from(now)));
        if (!where.isEmpty()) args.add(actor.id());
        return jdbc.queryForObject(sql, (row, index) -> new OrderValues(row.getLong(1),
                row.getLong(2), row.getLong(3), row.getLong(4), row.getLong(5),
                row.getLong(6), row.getBigDecimal(7)), args.toArray());
    }

    private TaskValues tasks(Actor actor, Instant monthStart, Instant dayStart,
            Instant tomorrow, Instant now) {
        String where = actor.has("tasks.read.all") ? "" : " WHERE created_by=?";
        String sql = "SELECT count(*),"
                + "count(*) FILTER (WHERE status='CREATED'),"
                + "count(*) FILTER (WHERE status='IN_PROGRESS'),"
                + "count(*) FILTER (WHERE status='COMPLETED'),"
                + "count(*) FILTER (WHERE status='FAILED'),"
                + "count(*) FILTER (WHERE status IN ('CREATED','IN_PROGRESS') "
                + "AND delivery_deadline_at>=? AND delivery_deadline_at<?),"
                + "count(*) FILTER (WHERE status IN ('CREATED','IN_PROGRESS') "
                + "AND delivery_deadline_at<?),"
                + "count(*) FILTER (WHERE status='COMPLETED' AND ended_at>=? "
                + "AND ended_at<=?) FROM production_task" + where;
        List<Object> args = new ArrayList<>(List.of(Timestamp.from(dayStart),
                Timestamp.from(tomorrow), Timestamp.from(now), Timestamp.from(monthStart),
                Timestamp.from(now)));
        if (!where.isEmpty()) args.add(actor.id());
        return jdbc.queryForObject(sql, (row, index) -> new TaskValues(row.getLong(1),
                row.getLong(2), row.getLong(3), row.getLong(4), row.getLong(5),
                row.getLong(6), row.getLong(7), row.getLong(8)), args.toArray());
    }

    private Preference preference(UUID userId) {
        List<Preference> rows = jdbc.query("SELECT metric_keys::text,version "
                + "FROM user_dashboard_preference WHERE user_id=?", (row, index) ->
                new Preference(List.of(json.readValue(row.getString(1), String[].class)),
                        row.getLong(2)), userId);
        return rows.isEmpty() ? new Preference(List.of(), 0) : rows.getFirst();
    }
}

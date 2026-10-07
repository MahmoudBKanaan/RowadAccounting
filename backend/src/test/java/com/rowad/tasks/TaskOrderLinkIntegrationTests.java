package com.rowad.tasks;

import com.rowad.operations.BusinessRuleException;
import com.rowad.orders.OrderLineConfiguration;
import com.rowad.orders.OrderQueryService;
import com.rowad.orders.OrderService;
import com.rowad.orders.OrderUpdateRequest;
import com.rowad.payments.PaymentService;
import com.rowad.payments.RefundService;
import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.api.OrderCreateRequestDto;
import com.rowad.shared.api.OrderItemRequestDto;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.shared.validation.TaskListQuery;
import com.rowad.tasks.files.TaskAttachmentService.Selection;
import com.rowad.tasks.files.FileDownloadController;
import com.rowad.tasks.files.TemporaryUploadService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.ContentDisposition;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class TaskOrderLinkIntegrationTests {
    private static final UUID PRINTING = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static TaskAcceptanceScope scope;

    @DynamicPropertySource static void disposable(DynamicPropertyRegistry registry) throws Exception {
        scope = TaskAcceptanceScope.open("rowad_order_task_");
        scope.bind(registry);
    }
    @AfterAll static void cleanup() throws Exception { if (scope != null) scope.close(); }
    @AfterEach void clearActor() {
        TaskAcceptanceScope.clearActor();
        if (manager != null) jdbc.update("DELETE FROM user_role WHERE user_id=? AND role_id="
                + "'00000000-0000-4000-8100-000000000003'", manager);
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private OrderService orders;
    @Autowired private OrderQueryService orderQueries;
    @Autowired private PaymentService payments;
    @Autowired private RefundService refunds;
    @Autowired private TaskDraftService tasks;
    @Autowired private TaskDetailService details;
    @Autowired private TaskQueryService taskQueries;
    @Autowired private TaskOrderItemService choices;
    @Autowired private TemporaryUploadService uploads;
    @Autowired private FileDownloadController downloads;
    private UUID owner;
    private UUID other;
    private UUID technician;
    private UUID cashier;
    private UUID manager;
    private UUID x;
    private UUID f;
    private UUID d;

    @BeforeEach void seed() {
        owner = scope.user(jdbc, "EMPLOYEE", "منشئ الطلب");
        other = scope.user(jdbc, "EMPLOYEE", "منشئ آخر");
        technician = scope.user(jdbc, "TECHNICIAN", "فني");
        cashier = scope.user(jdbc, "CASHIER", "أمين الصندوق");
        manager = scope.user(jdbc, "SYSTEM_MANAGER", "المدير");
        x = catalog("صنف X", "القطعة", "100.00");
        f = catalog("صنف F", "المتر الطولي", "50.00");
        d = catalog("صنف D", "القطعة", "80.00");
        TaskAcceptanceScope.actor(owner, 0);
    }

    @Test void oneOrMoreOrderLinesAreClaimedOnceAndKeepExactOrderValues() {
        UUID orderId = order(owner);
        List<UUID> lines = lines(orderId);
        assertEquals(3, choices.availableForOrder(orderId).size());
        assertEquals(1, choices.eligibleOrders("").size());

        var first = draft(orderId, lines.subList(0, 2));
        UUID taskId = tasks.create(first, TaskAcceptanceScope.key()).resourceId();
        var detail = details.get(taskId);
        assertEquals(orderId, detail.orderId());
        assertEquals(taskId, orderQueries.detail(orderId).lines().getFirst().taskId());
        assertEquals(taskId, orderQueries.detail(orderId).lines().get(1).taskId());
        assertNull(orderQueries.detail(orderId).lines().get(2).taskId());
        assertEquals(lines.subList(0, 2), detail.items().stream()
                .map(TaskOrderItemService.Item::orderLineId).toList());
        assertEquals(List.of("صنف X", "صنف F"), detail.items().stream()
                .map(TaskOrderItemService.Item::nameAr).toList());
        assertEquals("2.000", detail.items().getFirst().quantity().asJson());
        assertEquals(2, detail.items().getFirst().itemCount());
        assertEquals("", detail.items().getFirst().selectedOptionLabels());
        assertEquals("مواصفة X", detail.items().getFirst().note());
        assertEquals("200.00", detail.items().getFirst().grossAmount().asJson());
        assertEquals(new BigDecimal("150.000"), detail.items().get(1).lengthCm());
        assertEquals("3.000", detail.items().get(1).quantity().asJson());
        assertEquals("150.00", detail.items().get(1).grossAmount().asJson());
        assertEquals(List.of(false, false, true), choices.availableForOrder(orderId)
                .stream().map(TaskOrderItemService.Item::available).toList());
        assertEquals(1, choices.eligibleOrders("").getFirst().availableItems());

        BusinessRuleException duplicate = assertThrows(BusinessRuleException.class,
                () -> tasks.create(draft(orderId, List.of(lines.getFirst())),
                        TaskAcceptanceScope.key()));
        assertEquals("TASK_ORDER_ITEM_UNAVAILABLE", duplicate.code());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM production_task WHERE created_by=?",
                Integer.class, owner));
        assertEquals("TASK_ORDER_ITEMS_IMMUTABLE", assertThrows(BusinessRuleException.class,
                () -> tasks.update(taskId, 0, draft(orderId, List.of(lines.get(1))))).code());

        assertEquals("CONFLICT", ordersDeleteCode(orderId));
        assertEquals("CONFLICT", ordersUpdateCode(orderId, lines.getFirst()));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "UPDATE order_line SET note='غير مطابق' WHERE id=?", lines.getFirst()));

        TaskAcceptanceScope.actor(technician, 0);
        var technicianView = details.get(taskId);
        assertNull(technicianView.items().getFirst().grossAmount());
        assertEquals("مواصفة X", technicianView.items().getFirst().note());

        TaskAcceptanceScope.actor(owner, 0);
        tasks.create(draft(orderId, List.of(lines.get(2))), TaskAcceptanceScope.key());
        assertTrue(choices.eligibleOrders("").isEmpty());
    }

    @Test void foreignAndCrossOrderLinesAreRejectedBeforeAnyTaskIsSaved() {
        UUID ownOrder = order(owner);
        UUID foreignOrder = order(other);
        UUID ownLine = lines(ownOrder).getFirst();
        UUID foreignLine = lines(foreignOrder).getFirst();
        TaskAcceptanceScope.actor(owner, 0);
        assertEquals("TASK_ORDER_ITEM_UNAVAILABLE", assertThrows(BusinessRuleException.class,
                () -> tasks.create(draft(ownOrder, List.of(ownLine, foreignLine)),
                        TaskAcceptanceScope.key())).code());
        assertEquals("TASK_ORDER_NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> tasks.create(draft(foreignOrder, List.of(foreignLine)),
                        TaskAcceptanceScope.key())).code());
        assertEquals("TASK_ORDER_NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> choices.availableForOrder(foreignOrder)).code());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM production_task WHERE created_by=?",
                Integer.class, owner));
    }

    @Test void unpaidAndRefundedOrdersCannotProvideTaskItemsButPartialAndFullPaymentsCan() {
        UUID unpaid = unpaidOrder(owner);
        UUID partial = unpaidOrder(owner);
        UUID paid = order(owner);
        UUID refunded = order(owner);
        TaskAcceptanceScope.actor(cashier, 0);
        payments.confirm(partial, new MoneyAmount(new BigDecimal("10.00")),
                TaskAcceptanceScope.key());
        TaskAcceptanceScope.actor(manager, 0);
        refunds.confirm(refunded, "استرداد اختباري", TaskAcceptanceScope.key());

        TaskAcceptanceScope.actor(owner, 0);
        assertEquals(java.util.Set.of(partial, paid), choices.eligibleOrders("").stream()
                .map(TaskOrderItemService.OrderChoice::id)
                .collect(java.util.stream.Collectors.toSet()));
        assertEquals("TASK_ORDER_PAYMENT_REQUIRED", assertThrows(BusinessRuleException.class,
                () -> choices.availableForOrder(unpaid)).code());
        assertEquals("TASK_ORDER_REFUNDED", assertThrows(BusinessRuleException.class,
                () -> choices.availableForOrder(refunded)).code());
        assertEquals("TASK_ORDER_PAYMENT_REQUIRED", assertThrows(BusinessRuleException.class,
                () -> tasks.create(draft(unpaid, List.of(lines(unpaid).getFirst())),
                        TaskAcceptanceScope.key())).code());
        assertEquals("TASK_ORDER_REFUNDED", assertThrows(BusinessRuleException.class,
                () -> tasks.create(draft(refunded, List.of(lines(refunded).getFirst())),
                        TaskAcceptanceScope.key())).code());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM production_task WHERE created_by=?",
                Integer.class, owner));

        UUID taskId = tasks.create(draft(partial, List.of(lines(partial).getFirst())),
                TaskAcceptanceScope.key()).resourceId();
        assertEquals(partial, details.get(taskId).orderId());
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "INSERT INTO task_order_line(task_id,order_line_id,position) VALUES (?,?,?)",
                taskId, lines(unpaid).getFirst(), 2));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "INSERT INTO task_order_line(task_id,order_line_id,position) VALUES (?,?,?)",
                taskId, lines(refunded).getFirst(), 2));
        assertEquals(paid, details.get(tasks.create(draft(paid,
                List.of(lines(paid).getFirst())), TaskAcceptanceScope.key())
                .resourceId()).orderId());
    }

    @Test void filesAndApplicationOptionsStayWithTheirSelectedOrderLines() {
        UUID orderId = order(owner);
        List<UUID> selected = lines(orderId).subList(0, 2);
        UUID design = scope.upload(uploads, owner, "first-design.pdf");
        UUID mockup = scope.upload(uploads, owner, "second-mockup.pdf");
        var draft = new TaskDraftService.Draft("مهمة بنود مستقلة", null, null, List.of(),
                List.of(new Selection(design, null, AttachmentKind.DESIGN, 1, selected.get(0)),
                        new Selection(mockup, null, AttachmentKind.MOCKUP, 2, selected.get(1))),
                orderId, selected, 24, List.of(
                        new TaskDraftService.LineOptions(selected.get(0), List.of("FOREX")),
                        new TaskDraftService.LineOptions(selected.get(1), List.of("METAL_BOARD"))));
        UUID taskId = tasks.create(draft, TaskAcceptanceScope.key()).resourceId();
        var saved = details.get(taskId);
        assertEquals(List.of(selected.get(0), selected.get(1)), saved.attachments().stream()
                .map(TaskDetailService.Attachment::orderLineId).toList());
        assertEquals(List.of("صنف X.pdf", "صنف F-150.pdf"), saved.attachments().stream()
                .map(TaskDetailService.Attachment::downloadName).toList());
        assertEquals("first-design.pdf", saved.attachments().getFirst().originalName());
        assertEquals("صنف F-150.pdf", ContentDisposition.parse(downloads.download(
                saved.attachments().get(1).id()).getHeaders()
                .getFirst("Content-Disposition")).getFilename());
        assertEquals(java.util.Set.of("FOREX", "METAL_BOARD"), saved.lineOptions().stream()
                .map(TaskDetailService.LineOption::code).collect(java.util.stream.Collectors.toSet()));
        assertTrue(saved.applicationOptions().isEmpty());
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM task_line_application_option "
                + "WHERE task_id=?", Integer.class, taskId));

        var changed = new TaskDraftService.Draft("مهمة بنود مستقلة", null, null, List.of(),
                List.of(new Selection(null, saved.attachments().getFirst().id(),
                        AttachmentKind.DESIGN, 1, selected.get(1)),
                        new Selection(null, saved.attachments().get(1).id(),
                                AttachmentKind.MOCKUP, 2, selected.get(0))),
                orderId, selected, 24, List.of(
                        new TaskDraftService.LineOptions(selected.get(0), List.of("FOREX")),
                        new TaskDraftService.LineOptions(selected.get(1), List.of("FOREX"))));
        tasks.update(taskId, 0, changed);
        var updated = details.get(taskId);
        assertEquals(List.of(selected.get(1), selected.get(0)), updated.attachments().stream()
                .map(TaskDetailService.Attachment::orderLineId).toList());
        assertEquals(List.of("صنف F-150.pdf", "صنف X.pdf"), updated.attachments().stream()
                .map(TaskDetailService.Attachment::downloadName).toList());
        assertEquals("صنف F-150.pdf", ContentDisposition.parse(downloads.download(
                updated.attachments().getFirst().id()).getHeaders()
                .getFirst("Content-Disposition")).getFilename());
        assertEquals(2, updated.lineOptions().size());

        var wrongLine = new TaskDraftService.Draft("مهمة", null, null, List.of(),
                List.of(new Selection(null, updated.attachments().getFirst().id(),
                        AttachmentKind.DESIGN, 1, lines(orderId).get(2))), orderId, selected,
                24, List.of());
        assertEquals("TASK_ATTACHMENT_LINE_INVALID", assertThrows(BusinessRuleException.class,
                () -> tasks.update(taskId, 1, wrongLine)).code());
        var taskWide = new TaskDraftService.Draft("مهمة عامة", null, null,
                List.of("FOREX"), List.of(new Selection(scope.upload(uploads, owner,
                "task-wide.pdf"), null, AttachmentKind.DESIGN, 1)), orderId,
                List.of(lines(orderId).get(2)), 24);
        assertEquals("TASK_ITEM_RESOURCES_REQUIRED", assertThrows(BusinessRuleException.class,
                () -> tasks.create(taskWide, TaskAcceptanceScope.key())).code());
    }

    @Test void printSpecialistSeesNearestDeliveryDeadlineFirstAcrossPages() {
        UUID orderId = order(owner);
        List<UUID> orderLines = lines(orderId);
        var slow = draft(orderId, List.of(orderLines.get(0)));
        UUID slowId = tasks.create(new TaskDraftService.Draft(slow.title(), slow.description(),
                slow.conditions(), slow.optionCodes(), slow.attachments(), slow.orderId(),
                slow.orderLineIds(), 48), TaskAcceptanceScope.key()).resourceId();
        var urgent = draft(orderId, List.of(orderLines.get(1)));
        UUID urgentId = tasks.create(new TaskDraftService.Draft(urgent.title(), urgent.description(),
                urgent.conditions(), urgent.optionCodes(), urgent.attachments(), urgent.orderId(),
                urgent.orderLineIds(), 2), TaskAcceptanceScope.key()).resourceId();

        var detail = details.get(urgentId);
        assertEquals(2, detail.deliveryHours());
        assertEquals(detail.createdAt().plusSeconds(2 * 3600), detail.deliveryDeadlineAt());
        var invalid = new TaskDraftService.Draft("مهلة غير صالحة", null, null, List.of(),
                List.of(new Selection(null, detail.attachments().getFirst().id(),
                        AttachmentKind.DESIGN, 1)), orderId, List.of(orderLines.get(1)), 0);
        assertEquals("TASK_DELIVERY_HOURS_INVALID", assertThrows(BusinessRuleException.class,
                () -> tasks.update(urgentId, 0, invalid)).code());
        TaskAcceptanceScope.actor(technician, 0);
        var firstPage = taskQueries.list(TaskListQuery.parse(Map.of("status", "CREATED",
                "deadlinePriority", "true", "size", "1", "creatorId", owner.toString())));
        assertEquals(urgentId, firstPage.items().getFirst().id());
        assertEquals(2, firstPage.totalElements());
        var secondPage = taskQueries.list(TaskListQuery.parse(Map.of("status", "CREATED",
                "deadlinePriority", "true", "size", "1", "page", "1",
                "creatorId", owner.toString())));
        assertEquals(slowId, secondPage.items().getFirst().id());

        TaskAcceptanceScope.actor(owner, 0);
        var savedFile = details.get(slowId).attachments().getFirst();
        tasks.update(slowId, 0, new TaskDraftService.Draft("مهلة أقرب", null, null,
                List.of(), List.of(new Selection(null, savedFile.id(), AttachmentKind.DESIGN, 1,
                        orderLines.get(0))),
                orderId, List.of(orderLines.get(0)), 1));
        assertEquals(1, details.get(slowId).deliveryHours());
        TaskAcceptanceScope.actor(technician, 0);
        assertEquals(slowId, taskQueries.list(TaskListQuery.parse(Map.of("status", "CREATED",
                "deadlinePriority", "true", "size", "1", "creatorId", owner.toString())))
                .items().getFirst().id());
    }

    @Test void deletingDraftTaskDoesNotPermitSecondCreationForItsOrderLine() {
        UUID orderId = order(owner);
        UUID lineId = lines(orderId).getFirst();
        UUID taskId = tasks.create(draft(orderId, List.of(lineId)),
                TaskAcceptanceScope.key()).resourceId();
        tasks.delete(taskId, 0);

        assertEquals(List.of(false, true, true), choices.availableForOrder(orderId)
                .stream().map(TaskOrderItemService.Item::available).toList());
        assertEquals(2, choices.eligibleOrders("").getFirst().availableItems());
        assertEquals("TASK_ORDER_ITEM_UNAVAILABLE", assertThrows(BusinessRuleException.class,
                () -> tasks.create(draft(orderId, List.of(lineId)),
                        TaskAcceptanceScope.key())).code());
        assertEquals("CONFLICT", ordersDeleteCode(orderId));
    }

    private UUID catalog(String name, String unit, String price) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,?,?,'PRODUCT',?,?,true)", id, name, PRINTING, unit,
                new BigDecimal(price));
        return id;
    }

    private UUID order(UUID creator) {
        UUID id = unpaidOrder(creator);
        TaskAcceptanceScope.actor(cashier, 0);
        payments.confirm(id, TaskAcceptanceScope.key());
        TaskAcceptanceScope.actor(creator, 0);
        return id;
    }

    private UUID unpaidOrder(UUID creator) {
        TaskAcceptanceScope.actor(creator, 0);
        var input = new OrderCreateRequestDto("عميل ربط", "0512345678", null, null,
                "CATALOG", 0, List.of(
                new OrderItemRequestDto(x, 0L, quantity("2.000"), "مواصفة X", null,
                        new OrderLineConfiguration(2, null, null, List.of(), 0, null)),
                new OrderItemRequestDto(f, 0L, quantity("3.000"), null, null,
                        new OrderLineConfiguration(2, quantity("150.000"), null,
                                List.of(), 0, null)),
                new OrderItemRequestDto(d, 0L, quantity("1.000"), null, null,
                        new OrderLineConfiguration(1, null, null, List.of(), 0, null))));
        return orders.create(input, TaskAcceptanceScope.key()).resourceId();
    }

    private List<UUID> lines(UUID orderId) {
        return jdbc.query("SELECT id FROM order_line WHERE order_id=? ORDER BY position",
                (row, index) -> row.getObject(1, UUID.class), orderId);
    }

    private TaskDraftService.Draft draft(UUID orderId, List<UUID> ids) {
        UUID upload = scope.upload(uploads, owner, "design.pdf");
        return new TaskDraftService.Draft("مهمة بنود محفوظة", null, null, List.of(),
                List.of(new Selection(upload, null, AttachmentKind.DESIGN, 1,
                        ids.getFirst())), orderId, ids);
    }

    private String ordersDeleteCode(UUID id) {
        return assertThrows(BusinessRuleException.class,
                () -> orders.delete(id, 0)).status().name();
    }

    private String ordersUpdateCode(UUID id, UUID savedLine) {
        var input = new OrderUpdateRequest("عميل ربط", "0512345678", null, null,
                "CATALOG", 0, List.of(new OrderUpdateRequest.Line(savedLine, x, null,
                quantity("2.000"), null, null, false)));
        return assertThrows(BusinessRuleException.class,
                () -> orders.update(id, 0, input)).status().name();
    }

    private static QuantityAmount quantity(String value) {
        return new QuantityAmount(new BigDecimal(value));
    }
}

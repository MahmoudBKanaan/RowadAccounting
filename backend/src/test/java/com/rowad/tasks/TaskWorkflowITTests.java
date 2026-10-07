package com.rowad.tasks;

import com.rowad.identity.IdentityAdministrationService;
import com.rowad.identity.InitialCredentialService;
import com.rowad.identity.PasswordResetService;
import com.rowad.identity.SessionActor;
import com.rowad.identity.SessionRevocationService;
import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.validation.TaskListQuery;
import com.rowad.tasks.files.TaskAttachmentService.Selection;
import com.rowad.tasks.files.TemporaryUploadService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;

/** AT20–AT23, AT25–AT28 and task-related AT32 with real isolated PostgreSQL. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class TaskWorkflowITTests {
    private static TaskAcceptanceScope scope;

    @DynamicPropertySource static void disposable(DynamicPropertyRegistry registry) throws Exception {
        scope = TaskAcceptanceScope.open("rowad_workflow_");
        scope.bind(registry);
    }
    @AfterAll static void cleanup() throws Exception { if (scope != null) scope.close(); }
    @AfterEach void clearActor() {
        TaskAcceptanceScope.clearActor();
        jdbc.update("DELETE FROM user_role WHERE role_id="
                + "'00000000-0000-4000-8100-000000000003'");
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TemporaryUploadService uploads;
    @Autowired private TaskDraftService drafts;
    @Autowired private TaskExecutionService execution;
    @Autowired private TaskQueryService queries;
    @Autowired private TaskDetailService details;
    @Autowired private TaskOptionService options;
    @Autowired private IdentityAdministrationService administration;
    @Autowired private PasswordResetService passwords;
    @Autowired private InitialCredentialService credentials;
    @Autowired private SessionRevocationService revocations;
    private UUID owner;

    @BeforeEach void owner() {
        owner = scope.user(jdbc, "EMPLOYEE", "منشئ مهمة اختبار");
        TaskAcceptanceScope.actor(owner, 0);
    }

    private UUID create(UUID creator, String title, List<String> optionCodes, boolean mockup) {
        UUID design = scope.upload(uploads, creator, "design.pdf");
        var selected = new java.util.ArrayList<Selection>();
        selected.add(new Selection(design, null, AttachmentKind.DESIGN, 1));
        if (mockup) {
            UUID preview = scope.upload(uploads, creator, "mockup.pdf");
            selected.add(new Selection(preview, null, AttachmentKind.MOCKUP, 2));
        }
        TaskAcceptanceScope.actor(creator, 0);
        return drafts.create(new TaskDraftService.Draft(title, "وصف مستقل",
                "شروط التنفيذ محفوظة", optionCodes, selected),
                TaskAcceptanceScope.key()).resourceId();
    }

    private static void code(String expected, Runnable action) {
        assertEquals(expected, assertThrows(BusinessRuleException.class, action::run).code());
    }

    @Test void allSevenOptionsFourStatesAndCreatorCashierBoundaries() {
        long ordersBefore = jdbc.queryForObject("SELECT count(*) FROM sales_order", Long.class);
        var seeded = options.listActive();
        assertEquals(7, seeded.size());
        List<String> allCodes = seeded.stream().map(TaskOptionService.Option::code).toList();
        UUID mockupOnly = scope.upload(uploads, owner, "mockup-only.pdf");
        code("TASK_ATTACHMENTS_INVALID", () -> drafts.create(new TaskDraftService.Draft(
                "مهمة بلا تصميم", null, null, List.of(),
                List.of(new Selection(mockupOnly, null, AttachmentKind.MOCKUP, 1))),
                TaskAcceptanceScope.key()));

        UUID created = create(owner, "جديدة بخيارات سبعة", allCodes, true);
        var original = details.get(created);
        assertEquals(7, original.applicationOptions().size());
        assertEquals(Set.copyOf(seeded.stream().map(item -> item.label()).toList()),
                Set.copyOf(original.applicationOptions().stream()
                        .map(item -> item.label()).toList()));
        assertEquals("شروط التنفيذ محفوظة", original.conditions());
        assertEquals(List.of(AttachmentKind.DESIGN.name(), AttachmentKind.MOCKUP.name()),
                original.attachments().stream().map(TaskDetailService.Attachment::kind).toList());
        assertEquals(ordersBefore, jdbc.queryForObject("SELECT count(*) FROM sales_order", Long.class));

        UUID stranger = scope.user(jdbc, "EMPLOYEE", "منشئ آخر");
        TaskAcceptanceScope.actor(stranger, 0);
        assertThrows(AccessDeniedException.class, () -> drafts.update(created, 0,
                new TaskDraftService.Draft("تعديل غير مصرح", null, null, allCodes,
                        List.of(new Selection(null, original.attachments().getFirst().id(),
                                AttachmentKind.DESIGN, 1)))));
        assertThrows(AccessDeniedException.class, () -> drafts.delete(created, 0));
        assertEquals(0, queries.list(TaskListQuery.parse(Map.of())).totalElements());

        TaskAcceptanceScope.actor(owner, 0);
        var retained = original.attachments().stream().map(file -> new Selection(null,
                file.id(), AttachmentKind.valueOf(file.kind()), file.position())).toList();
        drafts.update(created, 0, new TaskDraftService.Draft("عنوان محدّث", "وصف مستقل",
                "شروط التنفيذ محفوظة", allCodes, retained));
        assertEquals("عنوان محدّث", details.get(created).title());
        UUID running = create(owner, "قيد التنفيذ", List.of(), false);
        UUID completed = create(owner, "مكتملة", List.of(), false);
        UUID failed = create(owner, "فاشلة", List.of(), false);
        UUID deleteCandidate = create(owner, "مسودة للحذف", List.of(), false);
        drafts.delete(deleteCandidate, 0);
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM production_task WHERE id=?",
                Integer.class, deleteCandidate));

        UUID technician = scope.user(jdbc, "TECHNICIAN", "فني تنفيذ");
        TaskAcceptanceScope.actor(technician, 0);
        execution.start(running, TaskAcceptanceScope.key());
        execution.start(completed, TaskAcceptanceScope.key());
        execution.complete(completed, TaskAcceptanceScope.key());
        execution.start(failed, TaskAcceptanceScope.key());
        code("TASK_FAILURE_REASON_INVALID", () -> execution.fail(failed,
                TaskAcceptanceScope.key(), "  "));
        execution.fail(failed, TaskAcceptanceScope.key(), " تعذر التنفيذ ");
        assertEquals("تعذر التنفيذ", details.get(failed).failureReason());
        assertThrows(AccessDeniedException.class, () -> execution.complete(created,
                TaskAcceptanceScope.key()));
        code("TASK_ALREADY_STARTED", () -> execution.start(completed, TaskAcceptanceScope.key()));

        TaskAcceptanceScope.actor(owner, 0);
        UUID late = scope.upload(uploads, owner, "late.pdf");
        code("ACTION_UNAVAILABLE", () -> drafts.update(running, 1,
                new TaskDraftService.Draft("إعادة كتابة ممنوعة", null, null, List.of(),
                        List.of(new Selection(late, null, AttachmentKind.DESIGN, 1)))));
        code("ACTION_UNAVAILABLE", () -> drafts.delete(running, 1));
        assertEquals("VERIFIED", jdbc.queryForObject(
                "SELECT state FROM temporary_upload WHERE id=?", String.class, late));
        assertEquals("قيد التنفيذ", details.get(running).title());

        UUID cashier = scope.user(jdbc, "CASHIER", "كاشير قارئ");
        TaskAcceptanceScope.actor(cashier, 0);
        assertEquals(4, queries.list(TaskListQuery.parse(Map.of())).totalElements());
        var unfinished = queries.list(TaskListQuery.parse(Map.of("status", "NOT_COMPLETED")));
        assertEquals(3, unfinished.totalElements());
        assertEquals(3, unfinished.items().size());
        assertEquals(false, unfinished.items().stream()
                .anyMatch(task -> task.status().equals("COMPLETED")));
        for (String status : List.of("CREATED", "IN_PROGRESS", "COMPLETED", "FAILED")) {
            assertEquals(1, queries.list(TaskListQuery.parse(Map.of("status", status)))
                    .totalElements(), status);
        }
        assertEquals("عنوان محدّث", queries.detail(created).title());
    }

    @Test void resetRevokesExecutingTechnicianButNeverReassignsOrRewritesHistory() throws Exception {
        UUID task = create(owner, "هوية تنفيذ تاريخية", List.of(), false);
        UUID technician = scope.user(jdbc, "TECHNICIAN", "الفني الأصلي");
        TaskAcceptanceScope.actor(technician, 0);
        execution.start(task, TaskAcceptanceScope.key());
        var stale = new SessionActor(technician, 0);
        AtomicBoolean streamCancelled = new AtomicBoolean();
        UUID manager;
        try (AutoCloseable registration = revocations.register(stale,
                () -> streamCancelled.set(true))) {
            manager = scope.user(jdbc, "SYSTEM_MANAGER", "مدير اختبار");
            TaskAcceptanceScope.actor(manager, 0);
            code("ASSIGNED_TASKS_IN_PROGRESS", () -> administration.disable(technician, false));
            var reset = passwords.reset(technician);
            assertTrue(streamCancelled.get());
            assertFalse(revocations.isCurrent(stale));
            assertEquals(technician, jdbc.queryForObject("SELECT assigned_technician_id "
                    + "FROM production_task WHERE id=?", UUID.class, task));
            TaskAcceptanceScope.actor(technician, 0);
            assertThrows(AuthenticationCredentialsNotFoundException.class,
                    () -> execution.complete(task, TaskAcceptanceScope.key()));
            assertEquals("IN_PROGRESS", jdbc.queryForObject("SELECT status "
                    + "FROM production_task WHERE id=?", String.class, task));
            credentials.changeCredential(technician, reset.temporaryPassword().toCharArray(),
                    "Task-Changed-2026!".toCharArray());
        }
        TaskAcceptanceScope.actor(technician, 2);
        execution.complete(task, TaskAcceptanceScope.key());
        TaskAcceptanceScope.actor(manager, 0);
        UUID employeeRole = jdbc.queryForObject("SELECT id FROM app_role WHERE code='EMPLOYEE'",
                UUID.class);
        administration.replaceUserRoles(technician, Set.of(employeeRole));
        administration.disable(technician, false);
        assertEquals(technician, jdbc.queryForObject("SELECT assigned_technician_id "
                + "FROM production_task WHERE id=?", UUID.class, task));
        assertEquals("الفني الأصلي", details.get(task).technicianName());
        assertEquals("COMPLETED", details.get(task).status());
    }
}

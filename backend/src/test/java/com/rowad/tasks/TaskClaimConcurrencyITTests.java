package com.rowad.tasks;

import com.rowad.operations.BusinessRuleException;
import com.rowad.shared.commands.CommandResult;
import com.rowad.tasks.files.TaskAttachmentService.Selection;
import com.rowad.tasks.files.TemporaryUploadService;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;

/** Real service races for AT24–AT29; no mocked lock or in-memory database. */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class TaskClaimConcurrencyITTests {
    private static TaskAcceptanceScope scope;

    @DynamicPropertySource static void disposable(DynamicPropertyRegistry registry) throws Exception {
        scope = TaskAcceptanceScope.open("rowad_taskrace_");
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
    @Autowired private TaskDetailService details;
    private UUID owner;

    @BeforeEach void owner() {
        owner = scope.user(jdbc, "EMPLOYEE", "مالك المهمة");
        TaskAcceptanceScope.actor(owner, 0);
    }

    private UUID create(String title) {
        UUID design = scope.upload(uploads, owner, "original.pdf");
        TaskAcceptanceScope.actor(owner, 0);
        return drafts.create(new TaskDraftService.Draft(title, "نص أصلي", "شرط أصلي",
                List.of(), List.of(new Selection(design, null, AttachmentKind.DESIGN, 1))),
                TaskAcceptanceScope.key()).resourceId();
    }

    private Object call(UUID actor, java.util.concurrent.Callable<?> operation) {
        TaskAcceptanceScope.actor(actor, 0);
        try { return operation.call(); }
        catch (Exception error) { return error; }
        finally { TaskAcceptanceScope.clearActor(); }
    }

    private static void go(CountDownLatch gate) {
        try { assertTrue(gate.await(10, TimeUnit.SECONDS)); }
        catch (InterruptedException error) { Thread.currentThread().interrupt();
            throw new IllegalStateException(error); }
    }

    @Test void competingTechniciansAndManagerTechnicianUnionHaveOneAssignee() throws Exception {
        UUID task = create("سباق بدء التنفيذ");
        UUID technician = scope.user(jdbc, "TECHNICIAN", "فني أول");
        UUID managerTechnician = scope.user(jdbc, "SYSTEM_MANAGER", "مدير وفني");
        scope.addRole(jdbc, managerTechnician, "TECHNICIAN");
        UUID employeeOnly = scope.user(jdbc, "EMPLOYEE", "موظف دون تنفيذ");
        CountDownLatch gate = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Object> first = workers.submit(() -> { go(gate); return call(technician,
                    () -> execution.start(task, TaskAcceptanceScope.key())); });
            Future<Object> second = workers.submit(() -> { go(gate); return call(managerTechnician,
                    () -> execution.start(task, TaskAcceptanceScope.key())); });
            gate.countDown();
            Object a = first.get(15, TimeUnit.SECONDS);
            Object b = second.get(15, TimeUnit.SECONDS);
            assertTrue((a instanceof CommandResult) != (b instanceof CommandResult));
            Object loser = a instanceof CommandResult ? b : a;
            assertInstanceOf(BusinessRuleException.class, loser);
            assertEquals("TASK_ALREADY_STARTED", ((BusinessRuleException) loser).code());
            assertTrue(((BusinessRuleException) loser).getMessage().contains("بدأ فني آخر"));
        }
        UUID winner = jdbc.queryForObject("SELECT assigned_technician_id FROM production_task "
                + "WHERE id=?", UUID.class, task);
        UUID other = winner.equals(technician) ? managerTechnician : technician;
        assertEquals(1, jdbc.queryForObject("SELECT version FROM production_task WHERE id=?",
                Integer.class, task));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM domain_event WHERE entity_id=? "
                + "AND event_type='TASK_STARTED'", Integer.class, task));
        TaskAcceptanceScope.actor(other, 0);
        assertThrows(AccessDeniedException.class,
                () -> execution.complete(task, TaskAcceptanceScope.key()));
        assertThrows(AccessDeniedException.class,
                () -> execution.fail(task, TaskAcceptanceScope.key(), "سبب صحيح"));
        TaskAcceptanceScope.actor(employeeOnly, 0);
        assertThrows(AccessDeniedException.class,
                () -> execution.complete(task, TaskAcceptanceScope.key()));
        TaskAcceptanceScope.actor(winner, 0);
        execution.complete(task, TaskAcceptanceScope.key());
        assertEquals(winner, details.get(task).assignedTechnicianId());
        assertEquals("COMPLETED", details.get(task).status());
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "UPDATE production_task SET assigned_technician_id=? WHERE id=?", other, task));
    }

    @Test void contentEditAndStartSerializeWithoutPostClaimRewrite() throws Exception {
        raceEditWithStart(false);
    }

    @Test void attachmentReplacementAndStartSerializeWithoutPostClaimFileChange() throws Exception {
        raceEditWithStart(true);
    }

    private void raceEditWithStart(boolean replaceFile) throws Exception {
        UUID task = create(replaceFile ? "سباق مرفق" : "سباق وصف");
        var before = details.get(task);
        UUID originalFile = before.attachments().getFirst().id();
        UUID freshUpload = replaceFile ? scope.upload(uploads, owner, "replacement.pdf") : null;
        TaskAcceptanceScope.actor(owner, 0);
        var selected = replaceFile
                ? List.of(new Selection(freshUpload, null, AttachmentKind.DESIGN, 1))
                : List.of(new Selection(null, originalFile, AttachmentKind.DESIGN, 1));
        var changed = new TaskDraftService.Draft("وصف معدّل قبل البدء", "جديد", "شرط جديد",
                List.of(), selected);
        UUID technician = scope.user(jdbc, "TECHNICIAN", "فني السباق");
        CountDownLatch gate = new CountDownLatch(1);
        Object edit;
        Object start;
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Object> editing = workers.submit(() -> { go(gate); return call(owner,
                    () -> drafts.update(task, 0, changed)); });
            Future<Object> claiming = workers.submit(() -> { go(gate); return call(technician,
                    () -> execution.start(task, TaskAcceptanceScope.key())); });
            gate.countDown();
            edit = editing.get(15, TimeUnit.SECONDS);
            start = claiming.get(15, TimeUnit.SECONDS);
        }
        if (start instanceof Throwable failure) {
            throw new AssertionError("Task claim failed during edit/start race", failure);
        }
        assertInstanceOf(CommandResult.class, start);
        assertTrue(edit instanceof TaskDraftService.Saved || edit instanceof BusinessRuleException,
                "Unexpected edit result: " + edit);
        TaskAcceptanceScope.actor(technician, 0);
        var after = details.get(task);
        assertEquals("IN_PROGRESS", after.status());
        assertEquals(technician, after.assignedTechnicianId());
        if (edit instanceof TaskDraftService.Saved) {
            assertEquals("وصف معدّل قبل البدء", after.title());
            assertEquals(2, after.version());
            if (replaceFile) assertNotEquals(originalFile, after.attachments().getFirst().id());
        } else {
            assertEquals("ACTION_UNAVAILABLE", ((BusinessRuleException) edit).code());
            assertEquals(before.title(), after.title());
            assertEquals(1, after.version());
            assertEquals(originalFile, after.attachments().getFirst().id());
        }
        UUID retained = after.attachments().getFirst().id();
        TaskAcceptanceScope.actor(owner, 0);
        assertEquals("ACTION_UNAVAILABLE", assertThrows(BusinessRuleException.class,
                () -> drafts.update(task, after.version(), changed)).code());
        assertEquals("ACTION_UNAVAILABLE", assertThrows(BusinessRuleException.class,
                () -> drafts.delete(task, after.version())).code());
        TaskAcceptanceScope.actor(technician, 0);
        assertEquals(retained, details.get(task).attachments().getFirst().id());
    }

    @Test void completeAndFailRaceLeavesExactlyOneTerminalOutcome() throws Exception {
        UUID task = create("سباق الإغلاق");
        UUID technician = scope.user(jdbc, "TECHNICIAN", "فني الإغلاق");
        TaskAcceptanceScope.actor(technician, 0);
        execution.start(task, TaskAcceptanceScope.key());
        CountDownLatch gate = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Object> complete = workers.submit(() -> { go(gate); return call(technician,
                    () -> execution.complete(task, TaskAcceptanceScope.key())); });
            Future<Object> fail = workers.submit(() -> { go(gate); return call(technician,
                    () -> execution.fail(task, TaskAcceptanceScope.key(), "تعذر التنفيذ")); });
            gate.countDown();
            Object a = complete.get(15, TimeUnit.SECONDS);
            Object b = fail.get(15, TimeUnit.SECONDS);
            assertTrue((a instanceof CommandResult) != (b instanceof CommandResult));
            assertInstanceOf(BusinessRuleException.class,
                    a instanceof CommandResult ? b : a);
        }
        TaskAcceptanceScope.actor(technician, 0);
        var after = details.get(task);
        assertTrue(Set.of("COMPLETED", "FAILED").contains(after.status()));
        assertEquals(2, after.version());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM domain_event WHERE entity_id=? "
                + "AND event_type IN ('TASK_COMPLETED','TASK_FAILED')", Integer.class, task));
        assertEquals("ACTION_UNAVAILABLE", assertThrows(BusinessRuleException.class,
                () -> execution.fail(task, TaskAcceptanceScope.key(), "محاولة ثانية")).code());
    }
}

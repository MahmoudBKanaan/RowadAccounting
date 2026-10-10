package com.rowad.tasks;

import com.rowad.identity.SessionActor;
import com.rowad.shared.commands.CommandResult;
import com.rowad.shared.validation.TaskListQuery;
import com.rowad.operations.BusinessRuleException;
import com.rowad.operations.MaintenanceService;
import com.rowad.operations.ClockMonitor;
import com.rowad.tasks.files.FileCleanupWorker;
import com.rowad.tasks.files.FileDownloadController;
import com.rowad.tasks.files.TaskAttachmentService.Selection;
import com.rowad.tasks.files.TemporaryUploadService;
import com.rowad.testing.DisposableDatabaseGuard;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class TaskAttachmentBindingIntegrationTests {
    private static final String SCHEMA = "rowad_bind_"
            + UUID.randomUUID().toString().replace("-", "");
    private static final byte[] PDF = "%PDF-1.7\nTask design fixture\n%%EOF\n"
            .getBytes(StandardCharsets.US_ASCII);
    private static Path root;

    @DynamicPropertySource
    static void isolatedDisposableSchema(DynamicPropertyRegistry registry) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        Path parent = Path.of("C:/RowadBuildCache/disposable").toRealPath();
        root = Files.createTempDirectory(parent, "rowad-bind-test-");
        try (Connection admin = migrationConnection(); Statement sql = admin.createStatement()) {
            sql.execute("CREATE SCHEMA " + SCHEMA);
            sql.execute("GRANT USAGE ON SCHEMA " + SCHEMA + " TO rowad_runtime");
        }
        String isolated = System.getenv("ROWAD_DB_URL") + "?currentSchema=" + SCHEMA;
        registry.add("spring.datasource.url", () -> isolated);
        registry.add("spring.flyway.url", () -> isolated);
        registry.add("spring.flyway.schemas", () -> SCHEMA);
        registry.add("spring.flyway.default-schema", () -> SCHEMA);
        registry.add("rowad.upload.root", () -> root.toString());
    }

    @AfterAll static void dropDisposableSchema() throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        try (Connection admin = migrationConnection(); Statement sql = admin.createStatement()) {
            sql.execute("DROP SCHEMA " + SCHEMA + " CASCADE");
        }
        Path parent = Path.of("C:/RowadBuildCache/disposable").toRealPath();
        if (root == null || !root.toRealPath().getParent().equals(parent)
                || !root.getFileName().toString().startsWith("rowad-bind-test-")) {
            throw new IllegalStateException("Unsafe binding-test cleanup path");
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                if (!path.normalize().startsWith(root) || Files.isSymbolicLink(path)) {
                    throw new IllegalStateException("Unexpected binding-test file");
                }
                Files.delete(path);
            }
        }
    }

    @Autowired private TaskDraftService drafts;
    @Autowired private TaskExecutionService execution;
    @Autowired private ClockMonitor clockMonitor;
    @Autowired private TaskDetailService details;
    @Autowired private TaskQueryService queries;
    @Autowired private TaskOptionService options;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TemporaryUploadService uploads;
    @Autowired private FileCleanupWorker cleanup;
    @Autowired private FileDownloadController downloads;
    @Autowired private MaintenanceService maintenance;
    @Autowired private TransactionTemplate transactions;
    @Autowired private tools.jackson.databind.ObjectMapper json;
    private UUID owner;

    @BeforeEach void owner() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        owner = user("EMPLOYEE");
        actor(owner);
    }

    @AfterEach void clearActor() { SecurityContextHolder.clearContext(); }

    @Test void createsIndependentTaskWithExactSeededAndSnapshottedOptions() {
        assertEquals(List.of(
                new TaskOptionService.Option("CLEAR_ACRYLIC", "تطبيق على أكريليك شفاف"),
                new TaskOptionService.Option("METAL_BOARD", "تطبيق على لوح معدني"),
                new TaskOptionService.Option("CUSTOMER_WALL", "تطبيق على جدار في موقع العميل"),
                new TaskOptionService.Option("VINYL_BOARD", "تطبيق على لوح فينيل"),
                new TaskOptionService.Option("FOREX", "تطبيق على فوركس"),
                new TaskOptionService.Option("WHITE_ACRYLIC", "تطبيق على أكريليك أبيض"),
                new TaskOptionService.Option("BLACK_ACRYLIC", "تطبيق على أكريليك أسود")),
                options.listActive());
        long ordersBefore = jdbc.queryForObject("SELECT count(*) FROM sales_order", Long.class);
        UUID design = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID mockup = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        var input = new TaskDraftService.Draft("تصميم مستقل", "وصف المهمة", "شروط التنفيذ",
                List.of("CLEAR_ACRYLIC", "VINYL_BOARD"), List.of(
                new Selection(design, null, AttachmentKind.DESIGN, 1),
                new Selection(mockup, null, AttachmentKind.MOCKUP, 2)));
        var result = drafts.create(input, UUID.randomUUID().toString());
        var detail = details.get(result.resourceId());
        assertEquals(201, result.statusCode());
        assertTrue(detail.displayNumber().matches("T-[0-9]{8}"));
        assertEquals("CREATED", detail.status());
        assertEquals(owner, detail.createdBy());
        assertEquals("تصميم مستقل", detail.title());
        assertEquals("وصف المهمة", detail.description());
        assertEquals("شروط التنفيذ", detail.conditions());
        assertNull(detail.assignedTechnicianId());
        assertNull(detail.startedAt());
        assertNull(detail.endedAt());
        assertNull(detail.failureReason());
        assertEquals(List.of(new TaskDetailService.Option("CLEAR_ACRYLIC",
                        "تطبيق على أكريليك شفاف"),
                new TaskDetailService.Option("VINYL_BOARD", "تطبيق على لوح فينيل")),
                detail.applicationOptions());
        assertEquals(2, detail.attachments().size());
        assertEquals(ordersBefore,
                jdbc.queryForObject("SELECT count(*) FROM sales_order", Long.class));
        actor(user("TECHNICIAN"));
        assertThrows(AccessDeniedException.class, options::listActive);
    }

    @Test void ownAndAllQueriesKeepDistinctCountsAndFileScope() {
        Instant fixtureStarted = Instant.now();
        UUID firstDesign = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID firstTask = drafts.create(new TaskDraftService.Draft("لوح رواد الأول", "تعليمات",
                "شروط", List.of("FOREX", "VINYL_BOARD"),
                List.of(new Selection(firstDesign, null, AttachmentKind.DESIGN, 1))),
                UUID.randomUUID().toString()).resourceId();
        UUID secondDesign = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID secondTask = drafts.create(new TaskDraftService.Draft("لوح رواد الثاني", null,
                null, List.of("FOREX"),
                List.of(new Selection(secondDesign, null, AttachmentKind.DESIGN, 1))),
                UUID.randomUUID().toString()).resourceId();
        UUID anotherEmployee = user("EMPLOYEE");
        UUID otherDesign = upload(anotherEmployee, "VERIFIED", Instant.now().plusSeconds(3600));
        actor(anotherEmployee);
        UUID otherTask = drafts.create(new TaskDraftService.Draft("لوح رواد الآخر", null,
                null, List.of("VINYL_BOARD"),
                List.of(new Selection(otherDesign, null, AttachmentKind.DESIGN, 1))),
                UUID.randomUUID().toString()).resourceId();
        assertEquals(1, queries.list(TaskListQuery.parse(Map.of())).totalElements());
        assertEquals(otherTask, queries.list(TaskListQuery.parse(Map.of())).items().getFirst().id());
        assertEquals("NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> queries.detail(firstTask)).code());
        assertEquals("NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> downloads.download(fileId(firstDesign))).code());

        actor(owner);
        var own = queries.list(TaskListQuery.parse(Map.of("optionCodes", "FOREX,VINYL_BOARD")));
        assertEquals(2, own.totalElements());
        assertEquals(2, own.items().size());
        assertEquals(0, queries.list(TaskListQuery.parse(Map.of(
                "creatorId", anotherEmployee.toString()))).totalElements());
        assertEquals("NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> queries.detail(otherTask)).code());
        var ownDetail = queries.detail(secondTask);
        assertEquals("تعليمات", queries.detail(firstTask).description());
        assertEquals(1, ownDetail.attachments().size());
        assertEquals(List.of(new TaskDetailService.Option("FOREX", "تطبيق على فوركس")),
                ownDetail.applicationOptions());
        assertTrue(ownDetail.availableActions().stream().filter(action ->
                action.name().equals("UPDATE") || action.name().equals("DELETE"))
                .allMatch(TaskDetailService.ActionHint::permitted));
        assertTrue(ownDetail.availableActions().stream().filter(action ->
                !action.name().equals("UPDATE") && !action.name().equals("DELETE"))
                .noneMatch(TaskDetailService.ActionHint::permitted));
        assertEquals(null, ownDetail.orderId());
        assertTrue(ownDetail.items().isEmpty());
        assertFalse(json.writeValueAsString(ownDetail).contains("grossTotal"));
        assertEquals(1, queries.list(TaskListQuery.parse(Map.of("search",
                ownDetail.displayNumber()))).totalElements());
        assertEquals(2, queries.list(TaskListQuery.parse(Map.of("size", "1"))).totalElements());
        assertEquals(1, queries.list(TaskListQuery.parse(Map.of("size", "1"))).items().size());

        UUID technician = user("TECHNICIAN");
        jdbc.update("UPDATE production_task SET status='IN_PROGRESS',"
                + "assigned_technician_id=?,started_at=CURRENT_TIMESTAMP,"
                + "updated_at=CURRENT_TIMESTAMP,version=version+1 WHERE id=?",
                technician, firstTask);
        for (String role : List.of("CASHIER", "SYSTEM_MANAGER", "TECHNICIAN")) {
            UUID reader = role.equals("TECHNICIAN") ? technician : user(role);
            actor(reader);
            var all = queries.list(TaskListQuery.parse(Map.of(
                    "optionCodes", "FOREX,VINYL_BOARD",
                    "createdFrom", fixtureStarted.toString())));
            assertEquals(3, all.totalElements(), role);
            assertEquals(3, all.items().size(), role);
            assertFalse(all.items().get(0).createdAt().isBefore(all.items().get(1).createdAt()));
            assertFalse(all.items().get(1).createdAt().isBefore(all.items().get(2).createdAt()));
            assertEquals(1, queries.list(TaskListQuery.parse(Map.of(
                    "status", "IN_PROGRESS",
                    "createdFrom", fixtureStarted.toString()))).totalElements());
            assertEquals(1, queries.list(TaskListQuery.parse(Map.of(
                    "creatorId", anotherEmployee.toString()))).totalElements());
            assertEquals(1, queries.list(TaskListQuery.parse(Map.of(
                    "technicianId", technician.toString()))).totalElements());
            assertEquals(3, queries.list(TaskListQuery.parse(Map.of(
                    "createdFrom", fixtureStarted.toString(),
                    "createdTo", Instant.now().plusSeconds(3600).toString()))).totalElements());
            var detail = queries.detail(firstTask);
            assertEquals(technician, detail.assignedTechnicianId());
            assertNotNull(detail.technicianName());
            assertNotNull(detail.startedAt());
            assertEquals(1, detail.attachments().size());
            assertEquals(role.equals("TECHNICIAN") ? 2 : 0,
                    detail.availableActions().stream().filter(
                            TaskDetailService.ActionHint::permitted).count());
            assertNotNull(downloads.download(fileId(firstDesign)));
            assertEquals(role.equals("TECHNICIAN") ? 1 : 0,
                    queries.list(TaskListQuery.parse(Map.of(
                            "myInProgress", "true"))).totalElements());
        }
    }

    @Test void draftEditRetainsSelectedLabelSnapshotAfterDefinitionChanges() {
        UUID design = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        var selected = List.of(new Selection(design, null, AttachmentKind.DESIGN, 1));
        UUID task = drafts.create(new TaskDraftService.Draft("تصميم", null, null,
                List.of("FOREX"), selected), UUID.randomUUID().toString()).resourceId();
        jdbc.update("UPDATE application_option SET name_ar=?,active=false,version=version+1 "
                + "WHERE code='FOREX'", "اسم جديد للاختبار");
        try {
            assertFalse(options.listActive().stream().anyMatch(item -> item.code().equals("FOREX")));
            var retained = List.of(new Selection(null, fileId(design), AttachmentKind.DESIGN, 1));
            drafts.update(task, 0, new TaskDraftService.Draft("تصميم معدل", null, null,
                    List.of("FOREX"), retained));
            assertEquals(List.of(new TaskDetailService.Option("FOREX", "تطبيق على فوركس")),
                    details.get(task).applicationOptions());
            assertCode("TASK_OPTION_INVALID", () -> drafts.update(task, 1,
                    new TaskDraftService.Draft("تصميم معدل", null, null,
                            List.of("FOREX", "MISSING_OPTION"), retained)));
            assertEquals(1L, jdbc.queryForObject("SELECT version FROM production_task WHERE id=?",
                    Long.class, task));
        } finally {
            jdbc.update("UPDATE application_option SET name_ar=?,active=true,version=version+1 "
                    + "WHERE code='FOREX'", "تطبيق على فوركس");
        }
    }

    @Test void bindsOnlyVerifiedOwnerUploadsAndConsumesThemAtomically() {
        UUID design = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID mockup = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        String key = UUID.randomUUID().toString();
        var request = draft(List.of(new Selection(design, null,
                AttachmentKind.DESIGN, 1), new Selection(mockup, null,
                AttachmentKind.MOCKUP, 2)));
        var result = drafts.create(request, key);
        assertEquals(201, result.statusCode());
        assertEquals(2L, count("SELECT count(*) FROM task_attachment WHERE task_id=?", result.resourceId()));
        assertEquals(1L, count("SELECT count(*) FROM task_attachment WHERE task_id=? "
                + "AND kind='DESIGN'", result.resourceId()));
        assertEquals("CONSUMED", state(design));
        assertEquals("CONSUMED", state(mockup));
        assertEquals(1L, count("SELECT count(*) FROM production_task WHERE id=? AND status='CREATED'",
                result.resourceId()));
        assertEquals(result.resourceId(), drafts.create(request, key).resourceId());
        assertEquals(1L, count("SELECT count(*) FROM production_task WHERE created_by=?", owner));
        assertCode("UPLOAD_NOT_STAGED", () -> drafts.create(draft(List.of(
                new Selection(design, null, AttachmentKind.DESIGN, 1))),
                UUID.randomUUID().toString()));
    }

    @Test void foreignCreatorAndUnrelatedRetainedFileCannotEdit() {
        UUID firstUpload = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID firstTask = create(firstUpload);
        UUID secondUpload = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID secondTask = create(secondUpload);
        assertCode("ATTACHMENT_NOT_RETAINED", () -> drafts.update(firstTask, 0,
                draft(List.of(new Selection(null, fileId(secondUpload),
                        AttachmentKind.DESIGN, 1)))));
        UUID intruder = user("EMPLOYEE");
        actor(intruder);
        assertThrows(AccessDeniedException.class, () -> drafts.update(firstTask, 0,
                draft(List.of(new Selection(null, fileId(firstUpload),
                        AttachmentKind.DESIGN, 1)))));
        actor(owner);
        assertEquals(1L, count("SELECT count(*) FROM task_attachment WHERE task_id=?", firstTask));
        assertEquals(1L, count("SELECT count(*) FROM task_attachment WHERE task_id=?", secondTask));
    }

    @Test void managerAndManagerEmployeeUnionCannotEditOrDeleteAnotherCreatorsTask() {
        UUID originalUpload = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID target = create(originalUpload);
        var unchanged = draft(List.of(new Selection(null, fileId(originalUpload),
                AttachmentKind.DESIGN, 1)));
        UUID manager = user("SYSTEM_MANAGER");
        actor(manager);
        assertThrows(AccessDeniedException.class, () -> drafts.update(target, 0, unchanged));
        assertThrows(AccessDeniedException.class, () -> drafts.delete(target, 0));
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='EMPLOYEE'", UUID.randomUUID(), manager);
        assertThrows(AccessDeniedException.class, () -> drafts.update(target, 0, unchanged));
        assertThrows(AccessDeniedException.class, () -> drafts.delete(target, 0));
        assertEquals(1L, count("SELECT count(*) FROM task_attachment WHERE task_id=?", target));
        assertEquals(0L, jdbc.queryForObject("SELECT version FROM production_task WHERE id=?",
                Long.class, target));

        UUID ownUpload = upload(manager, "VERIFIED", Instant.now().plusSeconds(3600));
        actor(manager);
        UUID ownTask = drafts.create(draft(List.of(new Selection(ownUpload, null,
                AttachmentKind.DESIGN, 1))), UUID.randomUUID().toString()).resourceId();
        drafts.update(ownTask, 0, draft(List.of(new Selection(null, fileId(ownUpload),
                AttachmentKind.DESIGN, 1))));
        drafts.delete(ownTask, 1);
        assertEquals(0L, count("SELECT count(*) FROM production_task WHERE id=?", ownTask));
    }

    @Test void lateAttachmentRejectionRollsBackSpecificationOptionsAndOriginalFiles() {
        UUID design = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID mockup = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID target = drafts.create(new TaskDraftService.Draft("النص الأصلي", "وصف أصلي",
                "شرط أصلي", List.of("FOREX"), List.of(
                new Selection(design, null, AttachmentKind.DESIGN, 1),
                new Selection(mockup, null, AttachmentKind.MOCKUP, 2))),
                UUID.randomUUID().toString()).resourceId();
        UUID otherUpload = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        create(otherUpload);
        var invalid = new TaskDraftService.Draft("نص لم يحفظ", "وصف لم يحفظ",
                "شرط لم يحفظ", List.of("VINYL_BOARD"), List.of(
                new Selection(null, fileId(otherUpload), AttachmentKind.DESIGN, 1)));
        assertCode("ATTACHMENT_NOT_RETAINED", () -> drafts.update(target, 0, invalid));
        var saved = details.get(target);
        assertEquals("النص الأصلي", saved.title());
        assertEquals("وصف أصلي", saved.description());
        assertEquals("شرط أصلي", saved.conditions());
        assertEquals(0, saved.version());
        assertEquals(List.of(new TaskDetailService.Option("FOREX", "تطبيق على فوركس")),
                saved.applicationOptions());
        assertEquals(2, saved.attachments().size());
        assertTrue(saved.attachments().stream().anyMatch(item -> item.id().equals(fileId(design))));
        assertTrue(saved.attachments().stream().anyMatch(item -> item.id().equals(fileId(mockup))));
    }

    @Test void missingOrChangedFinalBlobCannotBeBound() throws Exception {
        UUID selected = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID key = jdbc.queryForObject("SELECT final_storage_key FROM temporary_upload WHERE id=?",
                UUID.class, selected);
        Path finalBlob = root.resolve("final").resolve(key.toString()).resolve("blob");
        Files.write(finalBlob, "%PDF-1.7\npartial".getBytes(StandardCharsets.US_ASCII));
        assertCode("UPLOAD_CHANGED", () -> create(selected));
        assertEquals("VERIFIED", state(selected));
        assertEquals(0L, count("SELECT count(*) FROM production_task WHERE created_by=?", owner));
    }

    @Test void stagedUploadIsFinalizedInternallyBeforeBinding() {
        UUID staged = upload(owner, "STAGED", Instant.now().plusSeconds(3600));
        UUID task = create(staged);
        assertEquals("CONSUMED", state(staged));
        assertEquals(1L, count("SELECT count(*) FROM task_attachment WHERE task_id=? "
                + "AND kind='DESIGN'", task));
    }

    @Test void rejectsUnverifiedExpiredForeignAndInvalidSelectionsWithoutConsumption()
            throws Exception {
        UUID staged = upload(owner, "STAGED", Instant.now().plusSeconds(3600));
        UUID stageKey = jdbc.queryForObject("SELECT storage_key FROM temporary_upload WHERE id=?",
                UUID.class, staged);
        Files.write(root.resolve("staging").resolve(stageKey + ".part"),
                "partial".getBytes(StandardCharsets.US_ASCII));
        UUID expired = upload(owner, "VERIFIED", Instant.now().minusSeconds(1));
        UUID foreign = upload(user("EMPLOYEE"), "VERIFIED", Instant.now().plusSeconds(3600));
        assertCode("UPLOAD_CHANGED", () -> create(staged));
        assertCode("UPLOAD_EXPIRED", () -> create(expired));
        assertCode("UPLOAD_NOT_FOUND", () -> create(foreign));
        UUID good = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        assertCode("TASK_ATTACHMENTS_INVALID", () -> drafts.create(draft(List.of(
                new Selection(good, null, AttachmentKind.MOCKUP, 1))), UUID.randomUUID().toString()));
        assertCode("TASK_ATTACHMENTS_INVALID", () -> drafts.create(draft(List.of(
                new Selection(good, null, AttachmentKind.DESIGN, 1),
                new Selection(good, null, AttachmentKind.MOCKUP, 2))), UUID.randomUUID().toString()));
        assertCode("TASK_ATTACHMENTS_INVALID", () -> drafts.create(draft(List.of(
                new Selection(good, null, AttachmentKind.DESIGN, 1),
                new Selection(UUID.randomUUID(), null, AttachmentKind.MOCKUP, 1))),
                UUID.randomUUID().toString()));
        List<Selection> eleven = new ArrayList<>();
        for (int i = 1; i <= 11; i++) eleven.add(new Selection(UUID.randomUUID(), null,
                AttachmentKind.DESIGN, i));
        assertCode("TASK_ATTACHMENTS_INVALID", () -> drafts.create(draft(eleven),
                UUID.randomUUID().toString()));
        assertEquals("VERIFIED", state(good));
        assertEquals(0L, count("SELECT count(*) FROM production_task WHERE created_by=?", owner));
    }

    @Test void updateRetainsProvenanceAndReplacesOnlyWhileCreated() {
        UUID oldDesign = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID oldMockup = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID task = drafts.create(draft(List.of(
                new Selection(oldDesign, null, AttachmentKind.DESIGN, 1),
                new Selection(oldMockup, null, AttachmentKind.MOCKUP, 2))),
                UUID.randomUUID().toString()).resourceId();
        UUID designFile = fileId(oldDesign);
        Timestamp attachedAt = jdbc.queryForObject("SELECT attached_at FROM task_attachment "
                + "WHERE task_id=? AND file_id=?", Timestamp.class, task, designFile);
        UUID newMockup = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        var saved = drafts.update(task, 0, draft(List.of(
                new Selection(null, designFile, AttachmentKind.DESIGN, 2),
                new Selection(newMockup, null, AttachmentKind.MOCKUP, 1))));
        assertEquals(1, saved.version());
        assertEquals(attachedAt, jdbc.queryForObject("SELECT attached_at FROM task_attachment "
                + "WHERE task_id=? AND file_id=?", Timestamp.class, task, designFile));
        assertEquals(0L, count("SELECT count(*) FROM task_attachment WHERE task_id=? AND file_id=?",
                task, fileId(oldMockup)));
        assertEquals("CONSUMED", state(newMockup));
        assertCode("ACTION_UNAVAILABLE", () -> drafts.update(task, 0, draft(List.of(
                new Selection(null, designFile, AttachmentKind.DESIGN, 1)))));
    }

    @Test void claimAfterUploadWinsBeforeSaveAndLeavesUploadUnconsumed() throws Exception {
        UUID oldDesign = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID task = create(oldDesign);
        UUID newDesign = upload(owner, "STAGED", Instant.now().plusSeconds(3600));
        UUID technician = user("TECHNICIAN");
        CountDownLatch claimLocked = new CountDownLatch(1);
        CountDownLatch allowClaimCommit = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var claiming = executor.submit(() -> transactions.executeWithoutResult(status -> {
                jdbc.queryForObject("SELECT version FROM production_task WHERE id=? FOR UPDATE",
                        Long.class, task);
                claimLocked.countDown();
                try { assertTrue(allowClaimCommit.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException ex) { throw new RuntimeException(ex); }
                jdbc.update("UPDATE production_task SET status='IN_PROGRESS',"
                        + "assigned_technician_id=?,started_at=CURRENT_TIMESTAMP,"
                        + "updated_at=CURRENT_TIMESTAMP,version=version+1 WHERE id=?",
                        technician, task);
            }));
            assertTrue(claimLocked.await(5, TimeUnit.SECONDS));
            var editing = executor.submit(() -> {
                actor(owner);
                try {
                    return assertThrows(BusinessRuleException.class, () -> drafts.update(task, 0,
                            draft(List.of(new Selection(newDesign, null,
                                    AttachmentKind.DESIGN, 1))))).code();
                } finally { SecurityContextHolder.clearContext(); }
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!"VERIFIED".equals(state(newDesign)) && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertEquals("VERIFIED", state(newDesign),
                    "Upload must complete while the technician still holds the task lock");
            allowClaimCommit.countDown();
            claiming.get(10, TimeUnit.SECONDS);
            assertEquals("ACTION_UNAVAILABLE", editing.get(10, TimeUnit.SECONDS));
        }
        assertEquals("VERIFIED", state(newDesign));
        assertEquals(0L, count("SELECT count(*) FROM task_attachment WHERE task_id=? AND file_id=?",
                task, fileId(newDesign)));
        assertEquals("IN_PROGRESS", jdbc.queryForObject(
                "SELECT status FROM production_task WHERE id=?", String.class, task));
    }

    @Test void competingTechniciansCommitOneStartEventAndSameKeyReplaysTheWinner() throws Exception {
        UUID task = create(upload(owner, "VERIFIED", Instant.now().plusSeconds(3600)));
        UUID first = user("TECHNICIAN");
        UUID second = user("TECHNICIAN");
        String key = "start-" + UUID.randomUUID();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Object> left = workers.submit(() -> startAttempt(task, first, key, ready, release));
            Future<Object> right = workers.submit(() -> startAttempt(task, second, key, ready, release));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            release.countDown();
            Object one = left.get(15, TimeUnit.SECONDS);
            Object two = right.get(15, TimeUnit.SECONDS);
            assertTrue((one instanceof CommandResult) != (two instanceof CommandResult));
            assertTrue((one instanceof BusinessRuleException) != (two instanceof BusinessRuleException));
            CommandResult winner = one instanceof CommandResult result ? result : (CommandResult) two;
            BusinessRuleException loser = one instanceof BusinessRuleException failure
                    ? failure : (BusinessRuleException) two;
            UUID winnerId = one instanceof CommandResult ? first : second;
            assertEquals("TASK_ALREADY_STARTED", loser.code());
            assertEquals("بدأ فني آخر تنفيذ هذه المهمة. حدّث الصفحة للاطلاع على حالة المهمة.",
                    loser.getMessage());
            var body = json.readTree(winner.bodyJson());
            assertEquals(task.toString(), body.get("id").asText());
            assertEquals("IN_PROGRESS", body.get("status").asText());
            assertEquals(winnerId.toString(), body.get("assignedTechnicianId").asText());
            assertEquals(1, body.get("version").asLong());
            assertNotNull(body.get("startedAt"));
            assertEquals(winnerId, jdbc.queryForObject(
                    "SELECT assigned_technician_id FROM production_task WHERE id=?",
                    UUID.class, task));
            assertEquals(1L, count("SELECT count(*) FROM domain_event "
                    + "WHERE entity_id=? AND event_type='TASK_STARTED'", task));
            assertEquals(1L, count("SELECT count(*) FROM idempotency_record "
                    + "WHERE resource_id=? AND operation='tasks.start'", task));
            actor(winnerId);
            assertEquals(winner, execution.start(task, key));
            assertCode("TASK_ALREADY_STARTED", () -> execution.start(task,
                    "new-start-" + UUID.randomUUID()));
            assertEquals(1L, count("SELECT count(*) FROM domain_event "
                    + "WHERE entity_id=? AND event_type='TASK_STARTED'", task));
        }
    }

    @Test void startRequiresGrantAndDoesNotLimitTechnicianToOneInProgressTask() {
        UUID firstTask = create(upload(owner, "VERIFIED", Instant.now().plusSeconds(3600)));
        UUID secondTask = create(upload(owner, "VERIFIED", Instant.now().plusSeconds(3600)));
        assertThrows(AccessDeniedException.class, () -> execution.start(firstTask,
                "employee-start-" + UUID.randomUUID()));
        assertEquals("CREATED", jdbc.queryForObject(
                "SELECT status FROM production_task WHERE id=?", String.class, firstTask));
        UUID technician = user("TECHNICIAN");
        actor(technician);
        execution.start(firstTask, "first-start-" + UUID.randomUUID());
        execution.start(secondTask, "second-start-" + UUID.randomUUID());
        assertEquals(2L, jdbc.queryForObject("SELECT count(*) FROM production_task "
                + "WHERE assigned_technician_id=? AND status='IN_PROGRESS'",
                Long.class, technician));
        assertEquals(0L, count("SELECT count(*) FROM idempotency_record "
                + "WHERE operation='tasks.start' AND actor_user_id=?", owner));
    }

    private Object startAttempt(UUID task, UUID technician, String key,
            CountDownLatch ready, CountDownLatch release) {
        actor(technician);
        ready.countDown();
        try {
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return execution.start(task, key);
        } catch (BusinessRuleException conflict) {
            return conflict;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(interrupted);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test void onlyAssignedTechnicianMayCloseAndFailureReasonIsValidatedAndTrimmed() {
        UUID task = create(upload(owner, "VERIFIED", Instant.now().plusSeconds(3600)));
        UUID assignee = user("TECHNICIAN");
        UUID otherTechnician = user("TECHNICIAN");
        actor(assignee);
        assertThrows(AccessDeniedException.class, () -> execution.complete(task,
                "premature-" + UUID.randomUUID()));
        execution.start(task, "assigned-start-" + UUID.randomUUID());
        actor(otherTechnician);
        assertThrows(AccessDeniedException.class, () -> execution.complete(task,
                "other-complete-" + UUID.randomUUID()));
        assertThrows(AccessDeniedException.class, () -> execution.fail(task,
                "other-fail-" + UUID.randomUUID(), "سبب صحيح"));
        actor(assignee);
        for (String reason : List.of("", "   ", "!!!", "\u202eسبب", "س".repeat(2001))) {
            assertCode("TASK_FAILURE_REASON_INVALID", () -> execution.fail(task,
                    "invalid-fail-" + UUID.randomUUID(), reason));
        }
        assertEquals("IN_PROGRESS", jdbc.queryForObject(
                "SELECT status FROM production_task WHERE id=?", String.class, task));
        String key = "valid-fail-" + UUID.randomUUID();
        var result = execution.fail(task, key, "  تعذر التنفيذ بسبب تلف التصميم  ");
        var body = json.readTree(result.bodyJson());
        assertEquals("FAILED", body.get("status").asText());
        assertEquals("تعذر التنفيذ بسبب تلف التصميم", body.get("failureReason").asText());
        assertEquals(2, body.get("version").asLong());
        assertEquals(result, execution.fail(task, key,
                "تعذر التنفيذ بسبب تلف التصميم"));
        assertCode("TASK_FAILURE_REASON_INVALID", () -> execution.fail(task,
                "blank-after-terminal-" + UUID.randomUUID(), "   "));
        assertCode("ACTION_UNAVAILABLE", () -> execution.complete(task,
                "complete-after-fail-" + UUID.randomUUID()));
        assertEquals(1L, count("SELECT count(*) FROM domain_event "
                + "WHERE entity_id=? AND event_type='TASK_FAILED'", task));
        assertEquals("تعذر التنفيذ بسبب تلف التصميم", jdbc.queryForObject(
                "SELECT failure_reason FROM production_task WHERE id=?", String.class, task));
    }

    @Test void simultaneousCompleteAndFailProduceOneTerminalResult() throws Exception {
        UUID task = create(upload(owner, "VERIFIED", Instant.now().plusSeconds(3600)));
        UUID assignee = user("TECHNICIAN");
        actor(assignee);
        execution.start(task, "race-start-" + UUID.randomUUID());
        String completeKey = "race-complete-" + UUID.randomUUID();
        String failKey = "race-fail-" + UUID.randomUUID();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Object> complete = workers.submit(() -> closeAttempt(task, assignee,
                    completeKey, false, ready, release));
            Future<Object> fail = workers.submit(() -> closeAttempt(task, assignee,
                    failKey, true, ready, release));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            release.countDown();
            Object one = complete.get(15, TimeUnit.SECONDS);
            Object two = fail.get(15, TimeUnit.SECONDS);
            assertTrue((one instanceof CommandResult) != (two instanceof CommandResult));
            assertTrue((one instanceof BusinessRuleException) != (two instanceof BusinessRuleException));
            String status = jdbc.queryForObject(
                    "SELECT status FROM production_task WHERE id=?", String.class, task);
            assertEquals(one instanceof CommandResult ? "COMPLETED" : "FAILED", status);
            assertEquals(2L, jdbc.queryForObject(
                    "SELECT version FROM production_task WHERE id=?", Long.class, task));
            assertEquals(1L, count("SELECT count(*) FROM domain_event WHERE entity_id=? "
                    + "AND event_type IN ('TASK_COMPLETED','TASK_FAILED')", task));
            assertEquals(1L, count("SELECT count(*) FROM idempotency_record WHERE resource_id=? "
                    + "AND operation IN ('tasks.complete','tasks.fail')", task));
            assertEquals(true, jdbc.queryForObject("SELECT ended_at>=started_at "
                    + "FROM production_task WHERE id=?", Boolean.class, task));
            assertEquals(status.equals("FAILED"), jdbc.queryForObject(
                    "SELECT failure_reason IS NOT NULL FROM production_task WHERE id=?",
                    Boolean.class, task));
            actor(assignee);
            if (status.equals("COMPLETED")) {
                assertEquals(one, execution.complete(task, completeKey));
                assertCode("ACTION_UNAVAILABLE", () -> execution.fail(task,
                        "new-fail-" + UUID.randomUUID(), "سبب صحيح"));
            } else {
                assertEquals(two, execution.fail(task, failKey, "تعذر التنفيذ"));
                assertCode("ACTION_UNAVAILABLE", () -> execution.complete(task,
                        "new-complete-" + UUID.randomUUID()));
            }
        }
    }

    @Test void backwardsServerTimeLeavesTaskOpenAndSurfacesClockAnomaly() {
        UUID task = create(upload(owner, "VERIFIED", Instant.now().plusSeconds(3600)));
        UUID technician = user("TECHNICIAN");
        jdbc.update("UPDATE production_task SET status='IN_PROGRESS',"
                + "assigned_technician_id=?,started_at=now()+interval '1 day',"
                + "updated_at=now(),version=version+1 WHERE id=?", technician, task);
        actor(technician);
        assertCode("TASK_CLOCK_BACKWARDS", () -> execution.complete(task,
                "backwards-complete-" + UUID.randomUUID()));
        assertEquals("TASK_END_BEFORE_START", clockMonitor.snapshot().anomalyCode());
        assertEquals("IN_PROGRESS", jdbc.queryForObject(
                "SELECT status FROM production_task WHERE id=?", String.class, task));
        assertEquals(0L, count("SELECT count(*) FROM domain_event "
                + "WHERE entity_id=? AND event_type='TASK_COMPLETED'", task));
    }

    private Object closeAttempt(UUID task, UUID technician, String key, boolean fail,
            CountDownLatch ready, CountDownLatch release) {
        actor(technician);
        ready.countDown();
        try {
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return fail ? execution.fail(task, key, "تعذر التنفيذ")
                    : execution.complete(task, key);
        } catch (BusinessRuleException conflict) {
            return conflict;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(interrupted);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test void technicianClaimWinningRowLockPreventsConcurrentDelete() throws Exception {
        UUID design = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID task = create(design);
        UUID technician = user("TECHNICIAN");
        CountDownLatch claimLocked = new CountDownLatch(1);
        CountDownLatch allowClaimCommit = new CountDownLatch(1);
        CountDownLatch deleteStarted = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var claiming = executor.submit(() -> transactions.executeWithoutResult(status -> {
                jdbc.queryForObject("SELECT version FROM production_task WHERE id=? FOR UPDATE",
                        Long.class, task);
                claimLocked.countDown();
                try { assertTrue(allowClaimCommit.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException ex) { throw new RuntimeException(ex); }
                jdbc.update("UPDATE production_task SET status='IN_PROGRESS',"
                        + "assigned_technician_id=?,started_at=CURRENT_TIMESTAMP,"
                        + "updated_at=CURRENT_TIMESTAMP,version=version+1 WHERE id=?",
                        technician, task);
            }));
            assertTrue(claimLocked.await(5, TimeUnit.SECONDS));
            var deleting = executor.submit(() -> {
                actor(owner);
                deleteStarted.countDown();
                try {
                    return assertThrows(BusinessRuleException.class,
                            () -> drafts.delete(task, 0)).code();
                } finally { SecurityContextHolder.clearContext(); }
            });
            assertTrue(deleteStarted.await(5, TimeUnit.SECONDS));
            allowClaimCommit.countDown();
            claiming.get(10, TimeUnit.SECONDS);
            assertEquals("ACTION_UNAVAILABLE", deleting.get(10, TimeUnit.SECONDS));
        }
        assertEquals("IN_PROGRESS", jdbc.queryForObject(
                "SELECT status FROM production_task WHERE id=?", String.class, task));
        assertEquals(1L, count("SELECT count(*) FROM task_attachment WHERE task_id=?", task));
        assertEquals(0L, count("SELECT count(*) FROM file_cleanup_job WHERE storage_key=?",
                jdbc.queryForObject("SELECT storage_key FROM file_object WHERE id=?",
                        UUID.class, fileId(design))));
    }

    @Test void expiredStagingAndFinalizationOrphanAreRemovedByManagedKeys() throws Exception {
        UUID staged = upload(owner, "STAGED", Instant.now().minusSeconds(1));
        UUID stagingKey = jdbc.queryForObject("SELECT storage_key FROM temporary_upload WHERE id=?",
                UUID.class, staged);
        UUID finalKey = jdbc.queryForObject("SELECT final_storage_key FROM temporary_upload WHERE id=?",
                UUID.class, staged);
        Path stagingFile = root.resolve("staging").resolve(stagingKey + ".part");
        Path orphanDirectory = root.resolve("final").resolve(finalKey.toString());
        Files.createDirectory(orphanDirectory);
        Files.write(orphanDirectory.resolve("blob"), PDF);
        assertTrue(Files.isRegularFile(stagingFile));
        cleanup.runOnce();
        assertEquals(0L, count("SELECT count(*) FROM temporary_upload WHERE id=?", staged));
        assertFalse(Files.exists(stagingFile));
        assertFalse(Files.exists(orphanDirectory));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM file_cleanup_job "
                + "WHERE storage_key IN (?,?)", Long.class, stagingKey, finalKey));
    }

    @Test void retainedAttachmentSurvivesExpiryAndStaleCleanupJob() throws Exception {
        UUID upload = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID task = create(upload);
        UUID file = fileId(upload);
        UUID key = jdbc.queryForObject("SELECT storage_key FROM file_object WHERE id=?",
                UUID.class, file);
        jdbc.update("UPDATE temporary_upload SET expires_at=? WHERE id=?",
                Timestamp.from(Instant.now().minusSeconds(1)), upload);
        jdbc.update("INSERT INTO file_cleanup_job(id,storage_key,kind) VALUES (?,?,'FINAL')",
                UUID.randomUUID(), key);
        cleanup.runOnce();
        assertEquals(1L, count("SELECT count(*) FROM task_attachment WHERE task_id=?", task));
        assertEquals(1L, count("SELECT count(*) FROM file_object WHERE id=?", file));
        assertTrue(Files.isRegularFile(root.resolve("final").resolve(key.toString())
                .resolve("blob")));
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (var input = downloads.download(file).getBody().getInputStream()) { input.transferTo(bytes); }
        assertArrayEquals(PDF, bytes.toByteArray());
    }

    @Test void rowLockPrivilegeDoesNotPermitChangingImmutableFileMetadata() {
        UUID upload = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID file = fileId(upload);
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "UPDATE file_object SET id=id WHERE id=?", file));
        assertEquals(1L, count("SELECT count(*) FROM file_object WHERE id=?", file));
    }

    @Test void eligibleDeleteQueuesAndLaterRemovesOnlyUnreferencedDesign() throws Exception {
        UUID upload = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID task = create(upload);
        UUID file = fileId(upload);
        UUID key = jdbc.queryForObject("SELECT storage_key FROM file_object WHERE id=?",
                UUID.class, file);
        long oldNumber = jdbc.queryForObject("SELECT number_value FROM production_task WHERE id=?",
                Long.class, task);
        Path blob = root.resolve("final").resolve(key.toString()).resolve("blob");
        assertCode("ACTION_UNAVAILABLE", () -> drafts.delete(task, 1));
        drafts.delete(task, 0);
        assertEquals(0L, count("SELECT count(*) FROM production_task WHERE id=?", task));
        assertEquals(0L, count("SELECT count(*) FROM task_attachment WHERE task_id=?", task));
        UUID replacementUpload = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID replacementTask = create(replacementUpload);
        assertTrue(jdbc.queryForObject("SELECT number_value FROM production_task WHERE id=?",
                Long.class, replacementTask) > oldNumber);
        assertTrue(Files.isRegularFile(blob), "Business deletion only queues later physical cleanup");
        jdbc.update("UPDATE temporary_upload SET expires_at=? WHERE id=?",
                Timestamp.from(Instant.now().minusSeconds(1)), upload);
        cleanup.runOnce();
        assertFalse(Files.exists(blob));
        assertEquals(0L, count("SELECT count(*) FROM file_object WHERE id=?", file));
    }

    @Test void replacingOneAttachmentQueuesOnlyTheRemovedBlob() throws Exception {
        UUID designUpload = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID mockupUpload = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        UUID task = drafts.create(draft(List.of(
                new Selection(designUpload, null, AttachmentKind.DESIGN, 1),
                new Selection(mockupUpload, null, AttachmentKind.MOCKUP, 2))),
                UUID.randomUUID().toString()).resourceId();
        UUID designFile = fileId(designUpload);
        UUID mockupFile = fileId(mockupUpload);
        UUID designKey = jdbc.queryForObject("SELECT storage_key FROM file_object WHERE id=?",
                UUID.class, designFile);
        UUID mockupKey = jdbc.queryForObject("SELECT storage_key FROM file_object WHERE id=?",
                UUID.class, mockupFile);
        drafts.update(task, 0, draft(List.of(new Selection(null, designFile,
                AttachmentKind.DESIGN, 1))));
        assertEquals(1L, count("SELECT count(*) FROM task_attachment WHERE task_id=?", task));
        jdbc.update("UPDATE temporary_upload SET expires_at=? WHERE id=?",
                Timestamp.from(Instant.now().minusSeconds(1)), mockupUpload);
        cleanup.runOnce();
        assertFalse(Files.exists(root.resolve("final").resolve(mockupKey.toString())
                .resolve("blob")));
        assertTrue(Files.isRegularFile(root.resolve("final").resolve(designKey.toString())
                .resolve("blob")));
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (var input = downloads.download(designFile).getBody().getInputStream()) { input.transferTo(bytes); }
        assertArrayEquals(PDF, bytes.toByteArray());
    }

    @Test void cleanupSkipsAnExpiredUploadHeldByFinalizationLock() throws Exception {
        UUID staged = upload(owner, "STAGED", Instant.now().minusSeconds(1));
        UUID key = jdbc.queryForObject("SELECT storage_key FROM temporary_upload WHERE id=?",
                UUID.class, staged);
        Path file = root.resolve("staging").resolve(key + ".part");
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var finalizing = executor.submit(() -> transactions.executeWithoutResult(status -> {
                jdbc.queryForObject("SELECT id FROM temporary_upload WHERE id=? FOR UPDATE",
                        UUID.class, staged);
                locked.countDown();
                try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException ex) { throw new RuntimeException(ex); }
            }));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            cleanup.runOnce();
            assertTrue(Files.isRegularFile(file));
            assertEquals(1L, count("SELECT count(*) FROM temporary_upload WHERE id=?", staged));
            release.countDown();
            finalizing.get(10, TimeUnit.SECONDS);
        }
        cleanup.runOnce();
        assertFalse(Files.exists(file));
    }

    @Test void maintenancePausesCleanupUntilExplicitRelease() throws Exception {
        UUID staged = upload(owner, "STAGED", Instant.now().minusSeconds(1));
        UUID retainedUpload = upload(owner, "VERIFIED", Instant.now().plusSeconds(3600));
        create(retainedUpload);
        UUID retainedFile = fileId(retainedUpload);
        UUID key = jdbc.queryForObject("SELECT storage_key FROM temporary_upload WHERE id=?",
                UUID.class, staged);
        Path file = root.resolve("staging").resolve(key + ".part");
        UUID token = maintenance.prepare("file-cleanup-test");
        try {
            assertEquals(0, cleanup.runOnce().expiredUploads());
            assertTrue(Files.isRegularFile(file));
            assertEquals(1L, count("SELECT count(*) FROM temporary_upload WHERE id=?", staged));
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            try (var input = downloads.download(retainedFile).getBody().getInputStream()) { input.transferTo(bytes); }
            assertArrayEquals(PDF, bytes.toByteArray());
        } finally { maintenance.release(token, true); }
        cleanup.runOnce();
        assertFalse(Files.exists(file));
    }

    private UUID create(UUID upload) {
        return drafts.create(draft(List.of(new Selection(upload, null, AttachmentKind.DESIGN, 1))),
                UUID.randomUUID().toString()).resourceId();
    }
    private static TaskDraftService.Draft draft(List<Selection> selections) {
        return new TaskDraftService.Draft("تصميم اختبار", null, null, List.of(), selections);
    }
    private UUID user(String role) {
        UUID id = UUID.randomUUID();
        String username = "bind" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'مستخدم اختبار','test',false)",
                id, username, username);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code=?", UUID.randomUUID(), id, role);
        return id;
    }
    private UUID upload(UUID uploader, String state, Instant expires) {
        actor(uploader);
        try {
            UUID id = uploads.stage(new MockMultipartFile("file", "test.pdf",
                    "application/pdf", PDF)).uploadId();
            if ("VERIFIED".equals(state)) uploads.finalize(id);
            jdbc.update("UPDATE temporary_upload SET created_at=?,expires_at=? WHERE id=?",
                    Timestamp.from(expires.minusSeconds(7200)), Timestamp.from(expires), id);
            return id;
        } finally { actor(owner); }
    }
    private UUID fileId(UUID upload) {
        return jdbc.queryForObject("SELECT file_id FROM temporary_upload WHERE id=?",
                UUID.class, upload);
    }
    private String state(UUID upload) {
        return jdbc.queryForObject("SELECT state FROM temporary_upload WHERE id=?",
                String.class, upload);
    }
    private long count(String sql, UUID id) {
        return jdbc.queryForObject(sql, Long.class, id);
    }
    private long count(String sql, UUID first, UUID second) {
        return jdbc.queryForObject(sql, Long.class, first, second);
    }
    private void actor(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }
    private static void assertCode(String code, Runnable action) {
        assertEquals(code, assertThrows(BusinessRuleException.class, action::run).code());
    }
    private static Connection migrationConnection() throws Exception {
        return DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),
                System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
    }
}

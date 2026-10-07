package com.rowad.complaints;

import com.rowad.identity.SessionActor;
import com.rowad.identity.AdministrationSafetyService;
import com.rowad.identity.RoleAdminService;
import com.rowad.operations.BusinessRuleException;
import com.rowad.tasks.files.FileCleanupWorker;
import com.rowad.tasks.files.FileStore;
import com.rowad.tasks.files.TemporaryUploadService;
import com.rowad.testing.DisposableDatabaseGuard;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class ComplaintIntegrationTests {
    private static final String SCHEMA = "rowad_complaint_fixture_"
            + UUID.randomUUID().toString().replace("-", "");
    private static Path root;

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        Path parent = Path.of("C:/RowadBuildCache/disposable").toRealPath();
        root = Files.createTempDirectory(parent, "rowad-complaint-test-");
        String base = System.getenv("ROWAD_DB_URL");
        try (Connection admin = DriverManager.getConnection(base,
                System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
                Statement sql = admin.createStatement()) {
            sql.execute("CREATE SCHEMA " + SCHEMA);
            sql.execute("GRANT USAGE ON SCHEMA " + SCHEMA + " TO rowad_runtime");
        }
        String isolated = base + "?currentSchema=" + SCHEMA;
        registry.add("spring.datasource.url", () -> isolated);
        registry.add("spring.flyway.url", () -> isolated);
        registry.add("spring.flyway.schemas", () -> SCHEMA);
        registry.add("spring.flyway.default-schema", () -> SCHEMA);
        registry.add("rowad.upload.root", () -> root.toString());
    }

    @Autowired ComplaintService complaints;
    @Autowired ComplaintController controller;
    @Autowired AdministrationSafetyService roleSafety;
    @Autowired RoleAdminService roles;
    @Autowired TemporaryUploadService uploads;
    @Autowired FileStore files;
    @Autowired FileCleanupWorker cleanup;
    @Autowired JdbcTemplate jdbc;
    private UUID technician;
    private UUID employee;
    private UUID manager;

    @BeforeEach void users() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        technician = user("TECHNICIAN");
        employee = user("EMPLOYEE");
        manager = user("SYSTEM_MANAGER");
    }

    @AfterEach void clearActor() {
        SecurityContextHolder.clearContext();
        if (manager != null) {
            jdbc.update("DELETE FROM user_role WHERE user_id=? AND role_id="
                    + "'00000000-0000-4000-8100-000000000003'", manager);
        }
    }

    @AfterAll static void cleanupFixture() throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        if (!SCHEMA.matches("rowad_complaint_fixture_[0-9a-f]{32}"))
            throw new IllegalStateException("Unsafe test schema");
        try (Connection admin = DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),
                System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
                Statement sql = admin.createStatement()) {
            sql.execute("DROP SCHEMA " + SCHEMA + " CASCADE");
        }
        Path parent = Path.of("C:/RowadBuildCache/disposable").toRealPath();
        if (root != null && root.toRealPath().getParent().equals(parent)
                && root.getFileName().toString().startsWith("rowad-complaint-test-")) {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList())
                    Files.delete(path);
            }
        }
    }

    @Test void allUsersCanSubmitAndReadOwnWhileOnlyManagerCanReadAll() throws Exception {
        actor(technician);
        assertEquals(10, ComplaintService.Type.values().length);
        var upload = uploads.stage(new MockMultipartFile("file", "مرفق.pdf",
                "application/pdf", "%PDF-1.7\ncomplaint\n%%EOF".getBytes(StandardCharsets.US_ASCII)));
        var anonymous = complaints.create(new ComplaintService.CreateRequest(true,
                "PRINT_QUALITY", "جودة الطباعة", "تفاصيل الشكوى", List.of(upload.uploadId())));
        assertEquals("CONSUMED", jdbc.queryForObject(
                "SELECT state FROM temporary_upload WHERE id=?", String.class, upload.uploadId()));
        assertThrows(AccessDeniedException.class, () -> complaints.list(0, 20));
        assertEquals("PENDING", complaints.detail(anonymous.id()).complaint().status());
        assertEquals(1, complaints.mine(0, 20, new ComplaintService.Filters(
                null, null, null, null, null, null)).totalElements());
        UUID fileId = jdbc.queryForObject("SELECT file_id FROM complaint_attachment WHERE complaint_id=?",
                UUID.class, anonymous.id());
        assertEquals("مرفق.pdf", complaints.download(anonymous.id(), fileId).originalName());

        actor(employee);
        var named = complaints.create(new ComplaintService.CreateRequest(false,
                "ORDER_SERVICE", "تجربة خدمة", "شكوى دون مرفقات", List.of()));
        assertThrows(AccessDeniedException.class, () -> complaints.detail(anonymous.id()));
        assertEquals("COMPLAINT_FILE_NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> complaints.download(anonymous.id(), fileId)).code());
        assertThrows(BusinessRuleException.class, () -> complaints.create(
                new ComplaintService.CreateRequest(false, "OTHER", "مكرر", "نص",
                        List.of(upload.uploadId()))));

        actor(manager);
        assertTrue(roles.permissions().stream().anyMatch(permission ->
                "complaints.read".equals(permission.key()) && permission.protectedScope()));
        assertEquals("COMPLAINT_MANAGER_ONLY", assertThrows(BusinessRuleException.class,
                () -> roles.create(new RoleAdminService.CreateRole("COMPLAINT_READER",
                        "قارئ شكاوى", "", List.of("complaints.read")))).code());
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM role_permission rp "
                + "JOIN app_role r ON r.id=rp.role_id WHERE r.code='SYSTEM_MANAGER' "
                + "AND rp.permission_key='complaints.read'", Long.class));
        assertTrue(complaints.list(0, 20).totalElements() >= 2);
        var anonymousDetail = complaints.detail(anonymous.id());
        assertTrue(anonymousDetail.complaint().anonymous());
        assertNull(anonymousDetail.complaint().creatorName());
        assertEquals("تفاصيل الشكوى", anonymousDetail.body());
        assertEquals(fileId, anonymousDetail.attachments().getFirst().id());
        FileStore.Blob blob = complaints.download(anonymous.id(), fileId);
        files.verifyFinal(blob);
        assertEquals("مرفق.pdf", blob.originalName());
        var download = controller.download(anonymous.id(), fileId);
        assertEquals("nosniff", download.getHeaders().getFirst("X-Content-Type-Options"));
        assertTrue(download.getHeaders().getFirst("Content-Disposition").startsWith("attachment;"));
        assertEquals("رافع اختبار", complaints.detail(named.id()).complaint().creatorName());
        jdbc.update("UPDATE temporary_upload SET created_at=created_at-INTERVAL '2 days',"
                + "expires_at=created_at-INTERVAL '1 day' WHERE id=?", upload.uploadId());
        assertTrue(cleanup.runOnce().expiredUploads() >= 1);
        files.verifyFinal(blob);

        jdbc.update("DELETE FROM role_permission WHERE permission_key='complaints.read' "
                + "AND role_id=(SELECT id FROM app_role WHERE code='SYSTEM_MANAGER')");
        try {
            assertThrows(AccessDeniedException.class, () -> complaints.list(0, 20));
        } finally {
            jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) "
                    + "SELECT ?,id,'complaints.read' FROM app_role WHERE code='SYSTEM_MANAGER'",
                    UUID.randomUUID());
        }
    }

    @Test void managerDecidesOnceAndCreatorSeesReplyWithServerSideFilters() {
        actor(technician);
        var accepted = complaints.create(new ComplaintService.CreateRequest(true,
                "DESIGN", "مشكلة تصميم", "تفاصيل مشكلة التصميم", List.of()));
        var rejected = complaints.create(new ComplaintService.CreateRequest(false,
                "BILLING", "مشكلة فاتورة", "تفاصيل الفاتورة", List.of()));
        assertEquals(2, complaints.mine(0, 20, new ComplaintService.Filters(
                "PENDING", null, null, null, null, null)).totalElements());
        actor(manager);
        String day = LocalDate.ofInstant(accepted.createdAt(), ZoneId.of("Asia/Riyadh"))
                .toString();
        assertEquals(1, complaints.list(0, 20, new ComplaintService.Filters(
                "PENDING", "DESIGN", "مشكلة", true, day, day)).totalElements());
        assertEquals("COMPLAINT_FILTER_INVALID", assertThrows(BusinessRuleException.class,
                () -> complaints.list(0, 20, new ComplaintService.Filters(
                        "PENDING", null, null, null, "2026-09-28", "2026-09-27"))).code());
        assertEquals("COMPLAINT_DECISION_INVALID", assertThrows(BusinessRuleException.class,
                () -> complaints.decide(accepted.id(), new ComplaintService.Decision(
                        null, "رد", 0))).code());
        assertEquals("COMPLAINT_DECISION_INVALID", assertThrows(BusinessRuleException.class,
                () -> complaints.decide(accepted.id(), new ComplaintService.Decision(
                        "ACCEPTED", "  ", 0))).code());
        assertEquals(0, complaints.list(0, 20, new ComplaintService.Filters(
                "ACCEPTED", null, null, null, null, null)).totalElements());
        var result = complaints.decide(accepted.id(), new ComplaintService.Decision(
                "ACCEPTED", "عالجنا التصميم وسنتابع النتيجة.", 0));
        assertEquals("ACCEPTED", result.complaint().status());
        assertEquals(1, result.complaint().version());
        assertNotNull(result.complaint().decidedAt());
        assertEquals("COMPLAINT_ALREADY_DECIDED", assertThrows(BusinessRuleException.class,
                () -> complaints.decide(accepted.id(), new ComplaintService.Decision(
                        "REJECTED", "رد آخر", 0))).code());
        complaints.decide(rejected.id(), new ComplaintService.Decision(
                "REJECTED", "لم نجد خطأ في الفاتورة.", 0));
        assertEquals(0, complaints.list(0, 20, new ComplaintService.Filters(
                "PENDING", "DESIGN", null, null, null, null)).totalElements());
        actor(technician);
        assertEquals("عالجنا التصميم وسنتابع النتيجة.",
                complaints.detail(accepted.id()).complaint().decisionReply());
        assertEquals(1, complaints.mine(0, 20, new ComplaintService.Filters(
                "REJECTED", null, null, null, null, null)).totalElements());
        assertThrows(AccessDeniedException.class, () -> complaints.decide(accepted.id(),
                new ComplaintService.Decision("ACCEPTED", "غير مسموح", 1)));
        actor(employee);
        assertEquals(0, complaints.mine(0, 20, new ComplaintService.Filters(
                null, null, null, null, null, null)).totalElements());
        assertThrows(AccessDeniedException.class, () -> complaints.detail(accepted.id()));
    }

    @Test void validatesFieldsAndRejectsUnknownTypeOrRepeatedFiles() {
        actor(employee);
        assertEquals("COMPLAINT_INVALID", assertThrows(BusinessRuleException.class,
                () -> complaints.create(new ComplaintService.CreateRequest(false,
                        "UNKNOWN", "عنوان", "نص", List.of()))).code());
        assertEquals("COMPLAINT_INVALID", assertThrows(BusinessRuleException.class,
                () -> complaints.create(new ComplaintService.CreateRequest(false,
                        "OTHER", "  ", "نص", List.of()))).code());
        UUID repeated = UUID.randomUUID();
        assertEquals("COMPLAINT_INVALID", assertThrows(BusinessRuleException.class,
                () -> complaints.create(new ComplaintService.CreateRequest(false,
                        "OTHER", "عنوان", "نص", List.of(repeated, repeated)))).code());
        UUID managerRole = jdbc.queryForObject("SELECT id FROM app_role WHERE code='SYSTEM_MANAGER'",
                UUID.class);
        UUID employeeRole = jdbc.queryForObject("SELECT id FROM app_role WHERE code='EMPLOYEE'",
                UUID.class);
        assertEquals("COMPLAINT_MANAGER_ONLY", assertThrows(BusinessRuleException.class,
                () -> roleSafety.checkGrantReplacement(employeeRole,
                        java.util.Set.of("complaints.read"), managerRole, List.of())).code());
        SecurityContextHolder.clearContext();
        assertThrows(AuthenticationCredentialsNotFoundException.class,
                () -> complaints.create(new ComplaintService.CreateRequest(false,
                        "OTHER", "عنوان", "نص", List.of())));
        assertThrows(AuthenticationCredentialsNotFoundException.class,
                () -> complaints.list(0, 20));
    }

    private UUID user(String role) {
        UUID id = UUID.randomUUID();
        String name = "complaint" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'رافع اختبار','test',false)",
                id, name, name);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code=?", UUID.randomUUID(), id, role);
        return id;
    }

    private void actor(UUID id) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        new SessionActor(id, 0), null, List.of()));
    }
}

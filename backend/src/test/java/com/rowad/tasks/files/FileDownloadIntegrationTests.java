package com.rowad.tasks.files;

import com.rowad.identity.SessionActor;
import com.rowad.identity.PasswordService;
import com.rowad.orders.OrderService;
import com.rowad.payments.PaymentService;
import com.rowad.shared.api.OrderCreateRequestDto;
import com.rowad.shared.api.OrderItemRequestDto;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.operations.BusinessRuleException;
import com.rowad.tasks.AttachmentKind;
import com.rowad.tasks.TaskDraftService;
import com.rowad.testing.DisposableDatabaseGuard;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.security.KeyStore;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.zip.CRC32;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class FileDownloadIntegrationTests {
    private static final String SCHEMA = "rowad_file_read_"
            + UUID.randomUUID().toString().replace("-", "");
    private static final byte[] PDF = "%PDF-1.7\nArabic invoice? design only\n%%EOF\n"
            .getBytes(StandardCharsets.US_ASCII);
    private static Path root;
    private static Path keyStore;
    private static final String STORE_PASSWORD = "disposable-file-read-only";

    @DynamicPropertySource
    static void isolatedDisposableSchema(DynamicPropertyRegistry registry) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        Path parent = Path.of("C:/RowadBuildCache/disposable").toRealPath();
        root = Files.createTempDirectory(parent, "rowad-file-read-test-");
        keyStore = parent.resolve("rowad-file-read-https-"
                + UUID.randomUUID().toString().replace("-", "") + ".p12");
        Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool.exe");
        Process certificate = new ProcessBuilder(keytool.toString(), "-genkeypair", "-noprompt",
                "-alias", "rowadtest", "-keyalg", "RSA", "-keysize", "2048",
                "-storetype", "PKCS12", "-keystore", keyStore.toString(),
                "-storepass", STORE_PASSWORD, "-keypass", STORE_PASSWORD,
                "-validity", "1", "-dname", "CN=localhost",
                "-ext", "SAN=DNS:localhost,IP:127.0.0.1")
                .redirectErrorStream(true).start();
        byte[] certificateOutput = certificate.getInputStream().readAllBytes();
        if (certificate.waitFor() != 0 || !Files.isRegularFile(keyStore)) {
            throw new IllegalStateException("Disposable HTTPS certificate failed: "
                    + new String(certificateOutput, StandardCharsets.UTF_8));
        }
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
        registry.add("server.ssl.enabled", () -> "true");
        registry.add("server.ssl.key-store", () -> keyStore.toUri().toString());
        registry.add("server.ssl.key-store-type", () -> "PKCS12");
        registry.add("server.ssl.key-store-password", () -> STORE_PASSWORD);
        registry.add("server.ssl.key-alias", () -> "rowadtest");
    }

    @AfterAll static void removeDisposableResources() throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        try (Connection admin = migrationConnection(); Statement sql = admin.createStatement()) {
            sql.execute("DROP SCHEMA " + SCHEMA + " CASCADE");
        }
        Path parent = Path.of("C:/RowadBuildCache/disposable").toRealPath();
        if (root == null || !root.toRealPath().getParent().equals(parent)
                || !root.getFileName().toString().startsWith("rowad-file-read-test-")) {
            throw new IllegalStateException("Unsafe file-read test cleanup path");
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                if (!path.normalize().startsWith(root) || Files.isSymbolicLink(path)) {
                    throw new IllegalStateException("Unexpected file-read test path");
                }
                Files.delete(path);
            }
        }
        if (keyStore == null || !keyStore.toAbsolutePath().normalize().startsWith(parent)
                || !keyStore.getFileName().toString()
                        .matches("rowad-file-read-https-[0-9a-f]{32}\\.p12")) {
            throw new IllegalStateException("Unsafe file-read HTTPS cleanup path");
        }
        Files.deleteIfExists(keyStore);
    }

    @Autowired private FileDownloadController controller;
    @Autowired private TemporaryUploadService uploads;
    @Autowired private TaskDraftService drafts;
    @Autowired private OrderService orders;
    @Autowired private PaymentService payments;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PasswordService passwords;
    @Autowired private ObjectMapper json;
    @LocalServerPort private int port;
    private UUID owner;
    private UUID httpOrderId;
    private UUID httpTaskLineId;

    @BeforeEach void owner() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        owner = user("EMPLOYEE");
        actor(owner);
    }

    @AfterEach void clearActor() {
        SecurityContextHolder.clearContext();
        jdbc.update("DELETE FROM user_role WHERE role_id="
                + "'00000000-0000-4000-8100-000000000003'");
    }

    @Test void authorizedPdfAndNativeDownloadsPreserveBytesAndSafeHeaders() throws Exception {
        UUID pdfUpload = stage("تصميم-عميل.pdf", "application/pdf", PDF);
        byte[] nativeBytes = "opaque Adobe source bytes".getBytes(StandardCharsets.US_ASCII);
        UUID nativeUpload = stage("layout.ai", "application/octet-stream", nativeBytes);
        attach(pdfUpload, nativeUpload);
        UUID pdf = fileId(pdfUpload);
        UUID nativeFile = fileId(nativeUpload);
        assertDownload(pdf, PDF, "تصميم-عميل.pdf");
        assertDownload(nativeFile, nativeBytes, "layout.ai");
        assertCode("PREVIEW_UNSUPPORTED", () -> controller.thumbnail(pdf));
        assertCode("PREVIEW_UNSUPPORTED", () -> controller.thumbnail(nativeFile));
    }

    @Test void everyDownloadAndThumbnailRechecksCurrentParentTaskAccess() throws Exception {
        UUID pdfUpload = stage("design.pdf", "application/pdf", PDF);
        byte[] png = png(20, 10);
        UUID pngUpload = stage("sample.png", "image/png", png);
        attach(pdfUpload, pngUpload);
        UUID pdfFile = fileId(pdfUpload);
        UUID pngFile = fileId(pngUpload);
        UUID other = user("EMPLOYEE");
        actor(other);
        assertCode("NOT_FOUND", () -> controller.download(pdfFile));
        assertCode("NOT_FOUND", () -> controller.thumbnail(pngFile));
        assertCode("NOT_FOUND", () -> controller.download(UUID.randomUUID()));
        assertCode("NOT_FOUND", () -> controller.thumbnail(UUID.randomUUID()));
        UUID technician = user("TECHNICIAN");
        actor(technician);
        assertDownload(pdfFile, PDF, "design.pdf");
        assertEquals(MediaType.IMAGE_PNG, controller.thumbnail(pngFile).getHeaders().getContentType());
        jdbc.update("DELETE FROM user_role WHERE user_id=?", technician);
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> controller.download(pdfFile));
        actor(owner);
        jdbc.update("UPDATE app_user SET active=false WHERE id=?", owner);
        assertThrows(AuthenticationCredentialsNotFoundException.class,
                () -> controller.download(pdfFile));
    }

    @Test void unboundUploadIsNotDownloadable() {
        UUID upload = stage("unbound.pdf", "application/pdf", PDF);
        uploads.finalize(upload);
        assertCode("NOT_FOUND", () -> controller.download(fileId(upload)));
        assertCode("NOT_FOUND", () -> controller.thumbnail(fileId(upload)));
    }

    @Test void safePngThumbnailIsReencodedAndBounded() throws Exception {
        UUID pngUpload = stage("image.png", "image/png", png(1000, 500));
        attach(pngUpload);
        ResponseEntity<byte[]> response = controller.thumbnail(fileId(pngUpload));
        assertEquals(MediaType.IMAGE_PNG, response.getHeaders().getContentType());
        assertEquals("nosniff", response.getHeaders().getFirst("X-Content-Type-Options"));
        assertTrue(response.getBody().length <= ThumbnailService.MAX_OUTPUT_BYTES);
        BufferedImage rendered = ImageIO.read(new java.io.ByteArrayInputStream(response.getBody()));
        assertNotNull(rendered);
        assertTrue(rendered.getWidth() <= ThumbnailService.MAX_EDGE);
        assertTrue(rendered.getHeight() <= ThumbnailService.MAX_EDGE);
    }

    @Test void jpegPreviewIsPngButPassiveSvgIsAttachmentOnly() throws Exception {
        BufferedImage image = new BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream jpegBytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "jpeg", jpegBytes));
        UUID jpegUpload = stage("photo.jpg", "image/jpeg", jpegBytes.toByteArray());
        byte[] svg = ("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"8\" height=\"8\">"
                + "<rect width=\"8\" height=\"8\"/></svg>")
                .getBytes(StandardCharsets.UTF_8);
        UUID svgUpload = stage("art.svg", "image/svg+xml", svg);
        attach(jpegUpload, svgUpload);
        ResponseEntity<byte[]> jpegPreview = controller.thumbnail(fileId(jpegUpload));
        assertEquals(MediaType.IMAGE_PNG, jpegPreview.getHeaders().getContentType());
        assertNotNull(ImageIO.read(new java.io.ByteArrayInputStream(jpegPreview.getBody())));
        assertDownload(fileId(svgUpload), svg, "art.svg");
        assertCode("PREVIEW_UNSUPPORTED", () -> controller.thumbnail(fileId(svgUpload)));
    }

    @Test void oversizedRasterRemainsDownloadableWithoutPreview() throws Exception {
        byte[] oversized = oversizedPngHeader();
        UUID upload = stage("large.png", "image/png", oversized);
        attach(upload);
        assertCode("PREVIEW_TOO_LARGE", () -> controller.thumbnail(fileId(upload)));
        assertDownload(fileId(upload), oversized, "large.png");
    }

    @Test void realHttpsRouteRequiresSessionAndRechecksItOnEveryRequest() throws Exception {
        UUID pdfUpload = stage("secure.pdf", "application/pdf", PDF);
        UUID pngUpload = stage("secure.png", "image/png", png(24, 24));
        UUID taskId = attach(pdfUpload, pngUpload);
        UUID pdfFile = fileId(pdfUpload);
        UUID pngFile = fileId(pngUpload);
        String password = "File-Read-Test-2026!";
        String username = jdbc.queryForObject("SELECT username FROM app_user WHERE id=?",
                String.class, owner);
        jdbc.update("UPDATE app_user SET password_hash=? WHERE id=?",
                passwords.hash(password.toCharArray()), owner);
        HttpClient client = trustedClient();
        String pdfPath = "/api/v1/files/" + pdfFile + "/download";
        String thumbPath = "/api/v1/files/" + pngFile + "/thumbnail";
        assertEquals(401, get(client, "/api/v1/tasks", null).statusCode());
        assertEquals(401, get(client, pdfPath, null).statusCode());
        assertEquals(401, get(client, thumbPath, null).statusCode());

        HttpResponse<byte[]> csrf = get(client, "/api/v1/auth/csrf", null);
        String anonymousCookie = cookie(csrf);
        String csrfToken = json.readTree(csrf.body()).get("token").asText();
        byte[] loginBody = json.writeValueAsBytes(java.util.Map.of(
                "username", username, "password", password));
        HttpRequest loginRequest = HttpRequest.newBuilder(uri("/api/v1/auth/login"))
                .header("Cookie", anonymousCookie).header("X-CSRF-TOKEN", csrfToken)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(loginBody)).build();
        HttpResponse<byte[]> login = client.send(loginRequest, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, login.statusCode(), new String(login.body(), StandardCharsets.UTF_8));
        String session = cookie(login);
        HttpResponse<byte[]> downloaded = get(client, pdfPath, session);
        assertEquals(200, downloaded.statusCode());
        assertArrayEquals(PDF, downloaded.body());
        assertTrue(downloaded.headers().firstValue("Content-Disposition")
                .orElseThrow().startsWith("attachment;"));
        assertEquals("nosniff", downloaded.headers().firstValue("X-Content-Type-Options")
                .orElseThrow());
        HttpResponse<byte[]> thumbnail = get(client, thumbPath, session);
        assertEquals(200, thumbnail.statusCode());
        assertEquals("image/png", thumbnail.headers().firstValue("Content-Type").orElseThrow());
        HttpResponse<byte[]> taskDetail = get(client, "/api/v1/tasks/" + taskId, session);
        assertEquals(200, taskDetail.statusCode());
        String display = jdbc.queryForObject("SELECT display_number FROM production_task WHERE id=?",
                String.class, taskId);
        HttpResponse<byte[]> taskList = get(client, "/api/v1/tasks?search=" + display, session);
        assertEquals(200, taskList.statusCode());
        assertEquals(1, json.readTree(taskList.body()).get("totalElements").asInt());
        assertEquals(taskId.toString(), json.readTree(taskList.body())
                .get("items").get(0).get("id").asText());
        String detailJson = new String(taskDetail.body(), StandardCharsets.UTF_8);
        assertTrue(detailJson.contains("secure.pdf"));
        assertTrue(detailJson.contains(pdfFile.toString()));
        assertFalse(detailJson.contains("storageKey"));
        assertFalse(detailJson.contains("sha256"));
        assertFalse(detailJson.contains("grossTotal"));
        assertTrue(json.readTree(taskDetail.body()).get("orderId").isNull());
        assertTrue(json.readTree(taskDetail.body()).get("items").isEmpty());
        assertEquals(404, get(client, "/api/v1/files/" + UUID.randomUUID()
                + "/download", session).statusCode());
        jdbc.update("UPDATE app_user SET active=false WHERE id=?", owner);
        assertEquals(401, get(client, pdfPath, session).statusCode());
        assertEquals(401, get(client, thumbPath, session).statusCode());
    }

    @Test void realHttpsStageTaskSaveUpdateAndProtectedDownload() throws Exception {
        UUID catalog = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'صنف ملفات',?,'PRODUCT','قطعة',115.00,true)", catalog,
                UUID.fromString("00000000-0000-4000-8000-000000000001"));
        httpOrderId = orders.create(new OrderCreateRequestDto("عميل ملفات", "0512345678",
                null, null, "CATALOG", 0, List.of(
                new OrderItemRequestDto(catalog, 0L,
                        new QuantityAmount(new BigDecimal("1.000")), null, null),
                new OrderItemRequestDto(catalog, 0L,
                        new QuantityAmount(new BigDecimal("2.000")), null, null))),
                UUID.randomUUID().toString()).resourceId();
        List<UUID> taskLines = jdbc.query("SELECT id FROM order_line WHERE order_id=? "
                + "ORDER BY position", (row, index) -> row.getObject(1, UUID.class), httpOrderId);
        httpTaskLineId = taskLines.getFirst();
        actor(user("CASHIER"));
        payments.confirm(httpOrderId, UUID.randomUUID().toString());
        actor(owner);
        String password = "Task-Upload-Test-2026!";
        String username = jdbc.queryForObject("SELECT username FROM app_user WHERE id=?",
                String.class, owner);
        jdbc.update("UPDATE app_user SET password_hash=? WHERE id=?",
                passwords.hash(password.toCharArray()), owner);
        HttpClient client = trustedClient();
        HttpResponse<byte[]> anonymousCsrf = get(client, "/api/v1/auth/csrf", null);
        byte[] loginBody = json.writeValueAsBytes(java.util.Map.of(
                "username", username, "password", password));
        HttpResponse<byte[]> login = client.send(HttpRequest.newBuilder(uri("/api/v1/auth/login"))
                .header("Cookie", cookie(anonymousCsrf))
                .header("X-CSRF-TOKEN", json.readTree(anonymousCsrf.body()).get("token").asText())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(loginBody)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, login.statusCode());
        String session = cookie(login);
        String csrf = json.readTree(get(client, "/api/v1/auth/csrf", session).body())
                .get("token").asText();

        UUID firstUpload = uploadHttps(client, session, csrf, "agency.pdf", "application/pdf", PDF);
        byte[] createdInput = taskRequest("مهمة ملفات حقيقية", java.util.Map.of(
                "uploadId", firstUpload, "kind", "DESIGN", "position", 1));
        String createKey = UUID.randomUUID().toString();
        HttpResponse<byte[]> created = mutation(client, "POST", "/api/v1/tasks", session,
                csrf, createdInput, "Idempotency-Key", createKey);
        assertEquals(201, created.statusCode(), new String(created.body(), StandardCharsets.UTF_8));
        UUID taskId = UUID.fromString(json.readTree(created.body()).get("id").asText());
        assertEquals(201, mutation(client, "POST", "/api/v1/tasks", session, csrf,
                createdInput, "Idempotency-Key", createKey).statusCode());
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM production_task "
                + "WHERE created_by=? AND title=?", Long.class, owner, "مهمة ملفات حقيقية"));
        // The first staged ID is now CONSUMED and cannot be bound to a different task.
        assertEquals("CONSUMED", jdbc.queryForObject(
                "SELECT state FROM temporary_upload WHERE id=?", String.class, firstUpload));
        HttpResponse<byte[]> detail = get(client, "/api/v1/tasks/" + taskId, session);
        assertEquals(200, detail.statusCode());
        UUID firstFile = UUID.fromString(json.readTree(detail.body())
                .get("attachments").get(0).get("id").asText());
        assertEquals("صنف ملفات.pdf", json.readTree(detail.body()).get("attachments")
                .get(0).get("downloadName").asText());
        assertEquals("صنف ملفات.pdf", org.springframework.http.ContentDisposition.parse(
                get(client, "/api/v1/files/" + firstFile + "/download", session)
                        .headers().firstValue("Content-Disposition").orElseThrow())
                .getFilename());
        assertArrayEquals(PDF, get(client, "/api/v1/files/" + firstFile + "/download",
                session).body());

        byte[] image = png(36, 24);
        UUID secondUpload = uploadHttps(client, session, csrf, "sample.png", "image/png", image);
        byte[] updatedInput = taskRequest("مهمة ملفات حقيقية بعد التعديل",
                java.util.Map.of("retainedFileId", firstFile, "kind", "DESIGN", "position", 1),
                java.util.Map.of("uploadId", secondUpload, "kind", "MOCKUP", "position", 2));
        HttpResponse<byte[]> updated = mutation(client, "PUT", "/api/v1/tasks/" + taskId,
                session, csrf, updatedInput, "If-Match", "\"0\"");
        assertEquals(200, updated.statusCode(), new String(updated.body(), StandardCharsets.UTF_8));
        assertEquals(1, json.readTree(updated.body()).get("version").asInt());
        assertEquals(422, mutation(client, "PUT", "/api/v1/tasks/" + taskId,
                session, csrf, taskRequest("بلا تصميم",
                        java.util.Map.of("retainedFileId", firstFile, "kind", "MOCKUP",
                                "position", 1)), "If-Match", "\"1\"").statusCode());
        assertEquals("مهمة ملفات حقيقية بعد التعديل", json.readTree(get(client,
                "/api/v1/tasks/" + taskId, session).body()).get("title").asText());
        UUID manager = user("SYSTEM_MANAGER");
        String managerSession = loginAs(client, manager, "Manager-Task-Test-2026!");
        String managerCsrf = json.readTree(get(client, "/api/v1/auth/csrf", managerSession).body())
                .get("token").asText();
        byte[] foreignEdit = taskRequest("تعديل غير مخول",
                java.util.Map.of("retainedFileId", firstFile, "kind", "DESIGN", "position", 1));
        assertEquals(403, mutation(client, "PUT", "/api/v1/tasks/" + taskId,
                managerSession, managerCsrf, foreignEdit, "If-Match", "\"1\"").statusCode());
        assertEquals(403, mutation(client, "DELETE", "/api/v1/tasks/" + taskId,
                managerSession, managerCsrf, new byte[0], "If-Match", "\"1\"").statusCode());
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='EMPLOYEE'", UUID.randomUUID(), manager);
        managerSession = loginAs(client, manager, "Manager-Task-Test-2026!");
        managerCsrf = json.readTree(get(client, "/api/v1/auth/csrf", managerSession).body())
                .get("token").asText();
        assertEquals(403, mutation(client, "PUT", "/api/v1/tasks/" + taskId,
                managerSession, managerCsrf, foreignEdit, "If-Match", "\"1\"").statusCode());
        assertEquals(403, mutation(client, "DELETE", "/api/v1/tasks/" + taskId,
                managerSession, managerCsrf, new byte[0], "If-Match", "\"1\"").statusCode());
        assertEquals(409, mutation(client, "PUT", "/api/v1/tasks/" + taskId,
                session, csrf, taskRequest("نسخة قديمة",
                        java.util.Map.of("retainedFileId", firstFile, "kind", "DESIGN",
                                "position", 1)), "If-Match", "\"0\"").statusCode());
        UUID technician = user("TECHNICIAN");
        jdbc.update("UPDATE production_task SET status='IN_PROGRESS',"
                + "assigned_technician_id=?,started_at=now() WHERE id=?", technician, taskId);
        assertEquals(409, mutation(client, "PUT", "/api/v1/tasks/" + taskId,
                session, csrf, taskRequest("بعد بدء الإنتاج",
                        java.util.Map.of("retainedFileId", firstFile, "kind", "DESIGN",
                                "position", 1)), "If-Match", "\"1\"").statusCode());
        assertEquals(409, mutation(client, "DELETE", "/api/v1/tasks/" + taskId,
                session, csrf, new byte[0], "If-Match", "\"1\"").statusCode());
        assertArrayEquals(PDF, get(client, "/api/v1/files/" + firstFile + "/download",
                session).body());

        UUID deletableUpload = uploadHttps(client, session, csrf, "draft-to-delete.pdf",
                "application/pdf", PDF);
        httpTaskLineId = taskLines.get(1);
        HttpResponse<byte[]> deletable = mutation(client, "POST", "/api/v1/tasks", session,
                csrf, taskRequest("مسودة قابلة للحذف", java.util.Map.of(
                        "uploadId", deletableUpload, "kind", "DESIGN", "position", 1)),
                "Idempotency-Key", UUID.randomUUID().toString());
        assertEquals(201, deletable.statusCode());
        UUID deletableId = UUID.fromString(json.readTree(deletable.body()).get("id").asText());
        UUID deletableFile = fileId(deletableUpload);
        UUID deletableKey = jdbc.queryForObject("SELECT storage_key FROM file_object WHERE id=?",
                UUID.class, deletableFile);
        assertEquals(204, mutation(client, "DELETE", "/api/v1/tasks/" + deletableId,
                session, csrf, new byte[0], "If-Match", "\"0\"").statusCode());
        assertEquals(404, get(client, "/api/v1/tasks/" + deletableId, session).statusCode());
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM task_attachment WHERE task_id=?",
                Long.class, deletableId));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM file_cleanup_job "
                + "WHERE storage_key=? AND kind='FINAL'", Long.class, deletableKey));
    }

    private byte[] taskRequest(String title, java.util.Map<String, Object>... files) {
        List<java.util.Map<String, Object>> itemFiles = java.util.Arrays.stream(files)
                .map(file -> {
                    java.util.Map<String, Object> linked = new java.util.LinkedHashMap<>(file);
                    linked.put("orderLineId", httpTaskLineId);
                    return linked;
                }).toList();
        return json.writeValueAsBytes(java.util.Map.of("title", title,
                "applicationOptions", List.of(), "attachments", itemFiles,
                "orderId", httpOrderId, "orderLineIds", List.of(httpTaskLineId),
                "deliveryHours", 24));
    }

    @Test void realHttpsStartUsesSessionIdentityCsrfAndStableReplay() throws Exception {
        UUID design = stage("start-design.pdf", "application/pdf", PDF);
        UUID task = attach(design);
        UUID firstTechnician = user("TECHNICIAN");
        UUID secondTechnician = user("TECHNICIAN");
        HttpClient client = trustedClient();
        String employeeSession = loginAs(client, owner, "Employee-Start-Test-2026!");
        String employeeCsrf = json.readTree(get(client, "/api/v1/auth/csrf",
                employeeSession).body()).get("token").asText();
        String firstSession = loginAs(client, firstTechnician, "First-Start-Test-2026!");
        String firstCsrf = json.readTree(get(client, "/api/v1/auth/csrf",
                firstSession).body()).get("token").asText();
        String secondSession = loginAs(client, secondTechnician, "Second-Start-Test-2026!");
        String secondCsrf = json.readTree(get(client, "/api/v1/auth/csrf",
                secondSession).body()).get("token").asText();
        String path = "/api/v1/tasks/" + task + "/start";
        String key = "http-start-" + UUID.randomUUID();
        HttpResponse<byte[]> noCsrf = client.send(HttpRequest.newBuilder(uri(path))
                .header("Cookie", firstSession).header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(403, noCsrf.statusCode());
        assertEquals(403, mutation(client, "POST", path, employeeSession, employeeCsrf,
                new byte[0], "Idempotency-Key", key).statusCode());
        assertEquals(400, mutation(client, "POST", path, firstSession, firstCsrf,
                json.writeValueAsBytes(java.util.Map.of("assignedTechnicianId", secondTechnician)),
                "Idempotency-Key", key).statusCode());
        HttpResponse<byte[]> started = mutation(client, "POST", path, firstSession, firstCsrf,
                new byte[0], "Idempotency-Key", key);
        assertEquals(200, started.statusCode(), new String(started.body(), StandardCharsets.UTF_8));
        assertEquals(firstTechnician.toString(), json.readTree(started.body())
                .get("assignedTechnicianId").asText());
        HttpResponse<byte[]> replay = mutation(client, "POST", path, firstSession, firstCsrf,
                new byte[0], "Idempotency-Key", key);
        assertEquals(200, replay.statusCode());
        assertArrayEquals(started.body(), replay.body());
        HttpResponse<byte[]> lostRace = mutation(client, "POST", path, secondSession, secondCsrf,
                new byte[0], "Idempotency-Key", key);
        assertEquals(409, lostRace.statusCode());
        assertEquals("TASK_ALREADY_STARTED", json.readTree(lostRace.body()).get("code").asText());
        assertEquals("بدأ فني آخر تنفيذ هذه المهمة. حدّث الصفحة للاطلاع على حالة المهمة.",
                json.readTree(lostRace.body()).get("message").asText());
        assertEquals(firstTechnician.toString(), json.readTree(get(client,
                "/api/v1/tasks/" + task, secondSession).body())
                .get("assignedTechnicianId").asText());
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM domain_event "
                + "WHERE entity_id=? AND event_type='TASK_STARTED'", Long.class, task));
    }

    @Test void realHttpsTerminalRoutesRequireAssigneeAndValidOutcome() throws Exception {
        UUID firstTask = attach(stage("complete-design.pdf", "application/pdf", PDF));
        UUID secondTask = attach(stage("failure-design.pdf", "application/pdf", PDF));
        UUID technician = user("TECHNICIAN");
        UUID otherTechnician = user("TECHNICIAN");
        HttpClient client = trustedClient();
        String session = loginAs(client, technician, "Terminal-Task-Test-2026!");
        String csrf = json.readTree(get(client, "/api/v1/auth/csrf", session).body())
                .get("token").asText();
        String otherSession = loginAs(client, otherTechnician,
                "Other-Terminal-Test-2026!");
        String otherCsrf = json.readTree(get(client, "/api/v1/auth/csrf", otherSession).body())
                .get("token").asText();
        String firstBase = "/api/v1/tasks/" + firstTask;
        String secondBase = "/api/v1/tasks/" + secondTask;
        assertEquals(403, mutation(client, "POST", firstBase + "/complete",
                otherSession, otherCsrf, new byte[0], "Idempotency-Key",
                UUID.randomUUID().toString()).statusCode());
        assertEquals(200, mutation(client, "POST", firstBase + "/start", session, csrf,
                new byte[0], "Idempotency-Key", UUID.randomUUID().toString()).statusCode());
        assertEquals(403, mutation(client, "POST", firstBase + "/complete",
                otherSession, otherCsrf, new byte[0], "Idempotency-Key",
                UUID.randomUUID().toString()).statusCode());
        HttpResponse<byte[]> noCsrf = client.send(HttpRequest.newBuilder(uri(firstBase
                + "/complete")).header("Cookie", session)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(403, noCsrf.statusCode());
        assertEquals(400, mutation(client, "POST", firstBase + "/complete", session, csrf,
                json.writeValueAsBytes(java.util.Map.of("proof", "file")),
                "Idempotency-Key", UUID.randomUUID().toString()).statusCode());
        String completeKey = UUID.randomUUID().toString();
        HttpResponse<byte[]> completed = mutation(client, "POST", firstBase + "/complete",
                session, csrf, new byte[0], "Idempotency-Key", completeKey);
        assertEquals(200, completed.statusCode(), new String(completed.body(), StandardCharsets.UTF_8));
        assertEquals("COMPLETED", json.readTree(completed.body()).get("status").asText());
        assertTrue(json.readTree(completed.body()).get("failureReason").isNull());
        assertArrayEquals(completed.body(), mutation(client, "POST", firstBase + "/complete",
                session, csrf, new byte[0], "Idempotency-Key", completeKey).body());
        assertEquals(409, mutation(client, "POST", firstBase + "/fail", session, csrf,
                json.writeValueAsBytes(java.util.Map.of("failureReason", "سبب صحيح")),
                "Idempotency-Key", UUID.randomUUID().toString()).statusCode());

        assertEquals(200, mutation(client, "POST", secondBase + "/start", session, csrf,
                new byte[0], "Idempotency-Key", UUID.randomUUID().toString()).statusCode());
        assertEquals(422, mutation(client, "POST", secondBase + "/fail", session, csrf,
                json.writeValueAsBytes(java.util.Map.of("failureReason", "   ")),
                "Idempotency-Key", UUID.randomUUID().toString()).statusCode());
        assertEquals(400, mutation(client, "POST", secondBase + "/fail", session, csrf,
                json.writeValueAsBytes(java.util.Map.of("failureReason", "سبب صحيح",
                        "assignedTechnicianId", otherTechnician)),
                "Idempotency-Key", UUID.randomUUID().toString()).statusCode());
        String failKey = UUID.randomUUID().toString();
        HttpResponse<byte[]> failed = mutation(client, "POST", secondBase + "/fail",
                session, csrf, json.writeValueAsBytes(java.util.Map.of(
                        "failureReason", "  تعذر التنفيذ  ")),
                "Idempotency-Key", failKey);
        assertEquals(200, failed.statusCode(), new String(failed.body(), StandardCharsets.UTF_8));
        assertEquals("FAILED", json.readTree(failed.body()).get("status").asText());
        assertEquals("تعذر التنفيذ", json.readTree(failed.body()).get("failureReason").asText());
        assertEquals("FAILED", json.readTree(get(client, secondBase, session).body())
                .get("status").asText());
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM domain_event "
                + "WHERE entity_id=? AND event_type='TASK_FAILED'", Long.class, secondTask));
    }

    private UUID uploadHttps(HttpClient client, String session, String csrf,
            String name, String mime, byte[] bytes) throws Exception {
        String boundary = "rowad" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; "
                + "filename=\"" + name + "\"\r\nContent-Type: " + mime + "\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8));
        body.write(bytes);
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));
        HttpResponse<byte[]> response = client.send(HttpRequest.newBuilder(uri("/api/v1/uploads"))
                .header("Cookie", session).header("X-CSRF-TOKEN", csrf)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(201, response.statusCode(), new String(response.body(), StandardCharsets.UTF_8));
        assertEquals("STAGED", json.readTree(response.body()).get("status").asText());
        return UUID.fromString(json.readTree(response.body()).get("uploadId").asText());
    }

    private HttpResponse<byte[]> mutation(HttpClient client, String method, String path,
            String session, String csrf, byte[] body, String extraName, String extraValue)
            throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).header("Cookie", session)
                .header("X-CSRF-TOKEN", csrf).header(extraName, extraValue)
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofByteArray(body)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private String loginAs(HttpClient client, UUID userId, String password) throws Exception {
        jdbc.update("UPDATE app_user SET password_hash=? WHERE id=?",
                passwords.hash(password.toCharArray()), userId);
        String username = jdbc.queryForObject("SELECT username FROM app_user WHERE id=?",
                String.class, userId);
        HttpResponse<byte[]> anonymousCsrf = get(client, "/api/v1/auth/csrf", null);
        HttpResponse<byte[]> login = client.send(HttpRequest.newBuilder(uri("/api/v1/auth/login"))
                .header("Cookie", cookie(anonymousCsrf))
                .header("X-CSRF-TOKEN", json.readTree(anonymousCsrf.body()).get("token").asText())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(
                        java.util.Map.of("username", username, "password", password)))).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, login.statusCode(), new String(login.body(), StandardCharsets.UTF_8));
        return cookie(login);
    }

    private URI uri(String path) { return URI.create("https://127.0.0.1:" + port + path); }
    private HttpClient trustedClient() throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(keyStore)) {
            store.load(input, STORE_PASSWORD.toCharArray());
        }
        TrustManagerFactory trust = TrustManagerFactory.getInstance(
                TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, trust.getTrustManagers(), null);
        return HttpClient.newBuilder().sslContext(ssl).build();
    }
    private HttpResponse<byte[]> get(HttpClient client, String path, String session)
            throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).GET();
        if (session != null) request.header("Cookie", session);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }
    private static String cookie(HttpResponse<?> response) {
        String header = response.headers().allValues("Set-Cookie").stream()
                .filter(value -> value.startsWith("SESSION=")).findFirst().orElseThrow();
        return header.substring(0, header.indexOf(';'));
    }

    private void assertDownload(UUID file, byte[] original, String name) throws Exception {
        ResponseEntity<StreamingResponseBody> response = controller.download(file);
        assertEquals(MediaType.APPLICATION_OCTET_STREAM, response.getHeaders().getContentType());
        assertEquals(original.length, response.getHeaders().getContentLength());
        assertEquals("nosniff", response.getHeaders().getFirst("X-Content-Type-Options"));
        String disposition = response.getHeaders().getFirst("Content-Disposition");
        assertNotNull(disposition);
        assertTrue(disposition.startsWith("attachment;"));
        assertTrue(disposition.contains("filename"));
        assertEquals(name, org.springframework.http.ContentDisposition.parse(disposition)
                .getFilename());
        assertFalse(disposition.contains("../"));
        assertFalse(disposition.contains("\\"));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        response.getBody().writeTo(output);
        assertArrayEquals(original, output.toByteArray(), name);
    }

    private UUID stage(String name, String mime, byte[] bytes) {
        return uploads.stage(new MockMultipartFile("file", name, mime, bytes)).uploadId();
    }
    private UUID attach(UUID... uploadIds) {
        List<TaskAttachmentService.Selection> selections = new java.util.ArrayList<>();
        for (int index = 0; index < uploadIds.length; index++) {
            selections.add(new TaskAttachmentService.Selection(uploadIds[index], null,
                    index == 0 ? AttachmentKind.DESIGN : AttachmentKind.MOCKUP, index + 1));
        }
        return drafts.create(new TaskDraftService.Draft("مهمة تنزيل اختبار", null, null,
                List.of(), selections), UUID.randomUUID().toString()).resourceId();
    }
    private UUID fileId(UUID upload) {
        return jdbc.queryForObject("SELECT file_id FROM temporary_upload WHERE id=?",
                UUID.class, upload);
    }
    private UUID user(String role) {
        UUID id = UUID.randomUUID();
        String name = "download" + id.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'مستخدم اختبار','test',false)",
                id, name, name);
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code=?", UUID.randomUUID(), id, role);
        return id;
    }
    private static byte[] png(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", bytes));
        return bytes.toByteArray();
    }
    private static byte[] oversizedPngHeader() throws Exception {
        byte[] png = png(1, 1);
        for (int offset : new int[] {16, 20}) {
            png[offset] = 0;
            png[offset + 1] = 0;
            png[offset + 2] = 0x13;
            png[offset + 3] = (byte) 0x88; // 5000 x 5000 = 25 MP
        }
        CRC32 crc = new CRC32();
        crc.update(png, 12, 17);
        long value = crc.getValue();
        for (int index = 0; index < 4; index++) {
            png[29 + index] = (byte) (value >> (24 - 8 * index));
        }
        return png;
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

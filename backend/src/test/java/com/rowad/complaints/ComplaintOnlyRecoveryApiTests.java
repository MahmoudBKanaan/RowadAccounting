package com.rowad.complaints;

import com.rowad.identity.PasswordService;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

/** Invoked twice by the guarded host regression: original source, then fresh restore. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_COMPLAINT_RECOVERY_PHASE", matches = "source|restored")
class ComplaintOnlyRecoveryApiTests {
    private static final String PASSWORD = "Recovery-Test-2026!"; // synthetic fixture credential
    private static final String KEY_PASSWORD = "Recovery-TLS-Test-2026!";
    private static final String RUN = System.getenv("ROWAD_COMPLAINT_RECOVERY_RUN_ID");
    private static final String PHASE = System.getenv("ROWAD_COMPLAINT_RECOVERY_PHASE");
    private static Path root;
    private static Path uploadRoot;
    private static Path keyStore;

    @DynamicPropertySource static void isolatedInputs(DynamicPropertyRegistry registry) throws Exception {
        assertNotNull(RUN);
        assertTrue(RUN.matches("[a-f0-9]{32}"));
        root = Path.of(System.getenv("ROWAD_COMPLAINT_RECOVERY_ROOT")).toRealPath();
        Path base = Path.of("C:/RowadBuildCache/disposable/20-05-recovery-probe").toRealPath();
        assertEquals(base, root.getParent());
        assertTrue(root.getFileName().toString().matches("dump-[0-9]{8}T[0-9]{6}Z-[a-f0-9]{8}"));
        assertEquals(RUN, Files.readString(root.resolve("ROWAD_COMPLAINT_RECOVERY.marker")).trim());
        uploadRoot = Path.of(System.getenv("ROWAD_UPLOAD_ROOT")).toRealPath();
        keyStore = Path.of(System.getenv("ROWAD_COMPLAINT_RECOVERY_KEYSTORE")).toRealPath();
        assertTrue(uploadRoot.startsWith(root) && keyStore.startsWith(root));
        assertEquals("source".equals(PHASE) ? root.resolve("uploads")
                : root.resolve("fresh-restored").resolve("uploads"), uploadRoot);
        String url = System.getenv("ROWAD_DB_URL");
        assertTrue(url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]{2,5}/rowad_recovery_[a-f0-9]{8}"));
        try (var connection = DriverManager.getConnection(url, System.getenv("ROWAD_DB_MIGRATION_USER"),
                System.getenv("ROWAD_DB_MIGRATION_PASSWORD")); var sql = connection.createStatement()) {
            try (var row = sql.executeQuery("SELECT current_setting('rowad.disposable_recovery',true)")) {
                assertTrue(row.next()); assertEquals(RUN, row.getString(1));
            }
        }
        registry.add("server.ssl.enabled", () -> true);
        registry.add("server.ssl.key-store", () -> keyStore.toUri().toString());
        registry.add("server.ssl.key-store-type", () -> "PKCS12");
        registry.add("server.ssl.key-store-password", () -> KEY_PASSWORD);
        registry.add("rowad.upload.root", () -> uploadRoot.toString());
    }

    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired PasswordService passwords;

    @Test void complaintOnlyAttachmentSurvivesAuthorizedApiRecovery() throws Exception {
        String base = "https://127.0.0.1:" + port;
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("runId", RUN); evidence.put("phase", PHASE); evidence.put("origin", base);
        evidence.put("uploadRoot", uploadRoot.toString());
        Map<String, Object> sample;
        if ("source".equals(PHASE)) {
            try (var connection = migrationConnection()) {
                for (String role : List.of("manager", "owner", "unrelated")) {
                    UUID user = UUID.randomUUID();
                    try (var insert = connection.prepareStatement("INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES (?,?,?,'اختبار استعادة الشكوى',?,false)")) {
                        insert.setObject(1, user); insert.setString(2, "recovery_" + role);
                        insert.setString(3, "recovery_" + role); insert.setString(4, passwords.hash(PASSWORD.toCharArray()));
                        assertEquals(1, insert.executeUpdate());
                    }
                    try (var insert = connection.prepareStatement("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role WHERE code=?")) {
                        insert.setObject(1, UUID.randomUUID()); insert.setObject(2, user);
                        insert.setString(3, "manager".equals(role) ? "SYSTEM_MANAGER" : "EMPLOYEE");
                        assertEquals(1, insert.executeUpdate());
                    }
                }
            }
            byte[] original = ("%PDF-1.7\ncomplaint-only recovery " + RUN + "\n%%EOF\n").getBytes(StandardCharsets.US_ASCII);
            Files.write(root.resolve("original-complaint.pdf"), original);
            HttpClient owner = login(base, "owner");
            String boundary = "RowadRecovery" + RUN;
            byte[] multipart = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"complaint-only.pdf\"\r\nContent-Type: application/pdf\r\n\r\n"
                    + new String(original, StandardCharsets.US_ASCII) + "\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII);
            var upload = send(owner, base, "/api/v1/uploads", "POST", multipart, "multipart/form-data; boundary=" + boundary);
            assertEquals(201, upload.statusCode(), () -> new String(upload.body(), StandardCharsets.UTF_8));
            String uploadId = object(upload.body()).get("uploadId").toString();
            var created = send(owner, base, "/api/v1/complaints", "POST", json.writeValueAsBytes(Map.of(
                    "anonymous", false, "typeCode", "OTHER", "title", "شكوى استعادة بمرفق مستقل",
                    "body", "مرفق لا يرتبط بأي مهمة إنتاج", "uploadIds", List.of(uploadId))), "application/json");
            assertEquals(201, created.statusCode(), () -> new String(created.body(), StandardCharsets.UTF_8));
            String complaintId = object(created.body()).get("id").toString();
            String fileId; String storageKey;
            try (var connection = migrationConnection(); var sql = connection.prepareStatement("SELECT a.file_id,f.storage_key FROM complaint_attachment a JOIN file_object f ON f.id=a.file_id WHERE a.complaint_id=?")) {
                sql.setObject(1, UUID.fromString(complaintId));
                try (var row = sql.executeQuery()) { assertTrue(row.next()); fileId = row.getString(1); storageKey = row.getString(2); assertFalse(row.next()); }
            }
            sample = Map.of("complaintId", complaintId, "fileId", fileId, "storageKey", storageKey,
                    "originalSha256", sha(original), "originalByteSize", original.length);
            Files.writeString(root.resolve("complaint-sample.json"), json.writeValueAsString(sample));
        } else {
            sample = object(Files.readAllBytes(root.resolve("complaint-sample.json")));
            // A fresh restore must not inherit the source app's authenticated sessions.
            try (var connection = migrationConnection(); var sql = connection.createStatement();
                    var row = sql.executeQuery("SELECT count(*) FROM spring_session")) {
                assertTrue(row.next()); assertEquals(0, row.getLong(1));
            }
        }
        String complaintId = sample.get("complaintId").toString();
        String fileId = sample.get("fileId").toString();
        try (var connection = migrationConnection(); var sql = connection.prepareStatement("SELECT (SELECT count(*) FROM task_attachment WHERE file_id=?),(SELECT count(*) FROM complaint_attachment WHERE file_id=? AND complaint_id=?)")) {
            sql.setObject(1, UUID.fromString(fileId)); sql.setObject(2, UUID.fromString(fileId)); sql.setObject(3, UUID.fromString(complaintId));
            try (var row = sql.executeQuery()) { assertTrue(row.next()); assertEquals(0, row.getLong(1)); assertEquals(1, row.getLong(2)); }
        }
        String endpoint = "/api/v1/complaints/" + complaintId + "/files/" + fileId;
        int anonymous = get(client(), base + endpoint).statusCode(); assertEquals(401, anonymous);
        int unrelated = get(login(base, "unrelated"), base + endpoint).statusCode(); assertEquals(404, unrelated);
        Map<String, Object> hashes = new LinkedHashMap<>();
        for (String role : List.of("owner", "manager")) {
            var response = get(login(base, role), base + endpoint);
            assertEquals(200, response.statusCode(), () -> new String(response.body(), StandardCharsets.UTF_8));
            assertEquals("application/octet-stream", response.headers().firstValue("content-type").orElseThrow());
            assertEquals("nosniff", response.headers().firstValue("x-content-type-options").orElseThrow());
            assertTrue(response.headers().firstValue("content-disposition").orElseThrow().startsWith("attachment;"));
            assertEquals(sample.get("originalSha256"), sha(response.body()));
            assertArrayEquals(Files.readAllBytes(root.resolve("original-complaint.pdf")), response.body());
            hashes.put(role, Map.of("status", response.statusCode(), "sha256", sha(response.body()), "bytes", response.body().length));
            if ("restored".equals(PHASE)) Files.write(root.resolve("restored-" + role + "-download.pdf"), response.body());
        }
        evidence.putAll(sample); evidence.put("taskAttachmentCount", 0); evidence.put("complaintAttachmentCount", 1);
        evidence.put("anonymousStatus", anonymous); evidence.put("unrelatedUserStatus", unrelated);
        evidence.put("authorizedDownloads", hashes); evidence.put("state", "PASS");
        Files.writeString(root.resolve(PHASE + "-api-evidence.json"), json.writeValueAsString(evidence));
    }

    private java.sql.Connection migrationConnection() throws Exception {
        return DriverManager.getConnection(System.getenv("ROWAD_DB_URL"), System.getenv("ROWAD_DB_MIGRATION_USER"), System.getenv("ROWAD_DB_MIGRATION_PASSWORD"));
    }
    private HttpClient client() throws Exception {
        KeyStore trust = KeyStore.getInstance("PKCS12");
        try (var stream = Files.newInputStream(keyStore)) { trust.load(stream, KEY_PASSWORD.toCharArray()); }
        var factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); factory.init(trust);
        SSLContext tls = SSLContext.getInstance("TLS"); tls.init(null, factory.getTrustManagers(), null);
        return HttpClient.newBuilder().sslContext(tls).cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(10)).build();
    }
    private HttpClient login(String base, String role) throws Exception {
        HttpClient client = client();
        var response = send(client, base, "/api/v1/auth/login", "POST",
                json.writeValueAsBytes(Map.of("username", "recovery_" + role, "password", PASSWORD)), "application/json");
        assertEquals(200, response.statusCode(), () -> new String(response.body(), StandardCharsets.UTF_8));
        assertEquals("recovery_" + role, object(get(client, base + "/api/v1/auth/me").body()).get("username"));
        return client;
    }
    private HttpResponse<byte[]> send(HttpClient client, String base, String path, String method, byte[] body, String type) throws Exception {
        var csrfResponse = get(client, base + "/api/v1/auth/csrf");
        assertEquals(200, csrfResponse.statusCode(), () -> new String(csrfResponse.body(), StandardCharsets.UTF_8));
        Map<String, Object> csrf = object(csrfResponse.body());
        return client.send(HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(30))
                .header(csrf.get("headerName").toString(), csrf.get("token").toString()).header("Origin", base)
                .header("Idempotency-Key", UUID.randomUUID().toString()).header("Content-Type", type)
                .method(method, HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }
    private HttpResponse<byte[]> get(HttpClient client, String uri) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(uri)).timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
    }
    @SuppressWarnings("unchecked") private Map<String, Object> object(byte[] bytes) { return json.readValue(bytes, Map.class); }
    private String sha(byte[] bytes) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
}

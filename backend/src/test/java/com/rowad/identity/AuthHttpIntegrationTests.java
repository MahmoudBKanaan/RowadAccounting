package com.rowad.identity;

import com.rowad.testing.DisposableDatabaseGuard;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class AuthHttpIntegrationTests {
    private static final String TEST_STORE_PASSWORD = "disposable-https-test-only";
    private static Path testKeyStore;

    @DynamicPropertySource
    static void disposableOnly(DynamicPropertyRegistry properties) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        try {
            Path directory = Path.of("C:/RowadBuildCache/disposable").toRealPath();
            testKeyStore = directory.resolve("rowad-auth-https-"
                    + UUID.randomUUID().toString().replace("-", "") + ".p12");
            if (Files.exists(testKeyStore)) throw new IllegalStateException("Disposable keystore path exists");
            Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool.exe");
            Process process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-noprompt",
                    "-alias", "rowadtest", "-keyalg", "RSA", "-keysize", "2048",
                    "-storetype", "PKCS12", "-keystore", testKeyStore.toString(),
                    "-storepass", TEST_STORE_PASSWORD, "-keypass", TEST_STORE_PASSWORD,
                    "-validity", "1", "-dname", "CN=localhost",
                    "-ext", "SAN=DNS:localhost,IP:127.0.0.1")
                    .redirectErrorStream(true).start();
            byte[] output = process.getInputStream().readAllBytes();
            if (process.waitFor() != 0 || !Files.isRegularFile(testKeyStore)) {
                throw new IllegalStateException("Disposable HTTPS keytool failed: "
                        + new String(output, StandardCharsets.UTF_8));
            }
            properties.add("server.ssl.enabled", () -> "true");
            properties.add("server.ssl.key-store", () -> testKeyStore.toUri().toString());
            properties.add("server.ssl.key-store-type", () -> "PKCS12");
            properties.add("server.ssl.key-store-password", () -> TEST_STORE_PASSWORD);
            properties.add("server.ssl.key-alias", () -> "rowadtest");
        } catch (Exception failure) {
            throw new IllegalStateException("Could not prepare disposable local HTTPS test", failure);
        }
    }

    @AfterAll
    static void removeDisposableCertificate() throws Exception {
        if (testKeyStore != null) {
            Path expected = Path.of("C:/RowadBuildCache/disposable").toRealPath();
            if (!testKeyStore.toAbsolutePath().normalize().startsWith(expected)
                    || !testKeyStore.getFileName().toString()
                            .matches("rowad-auth-https-[0-9a-f]{32}\\.p12")) {
                throw new IllegalStateException("Unsafe test keystore cleanup target");
            }
            Files.deleteIfExists(testKeyStore);
        }
    }

    @LocalServerPort private int port;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PasswordService passwords;
    @Autowired private JdbcIndexedSessionRepository sessions;
    @Autowired private ObjectMapper mapper;
    @Autowired private LoginThrottle throttle;
    @Autowired private SessionRevocationService revocations;
    private HttpClient client;
    private UUID user;
    private String username;

    @BeforeEach
    void seedTestUser() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        try {
            KeyStore store = KeyStore.getInstance("PKCS12");
            try (var input = Files.newInputStream(testKeyStore)) {
                store.load(input, TEST_STORE_PASSWORD.toCharArray());
            }
            TrustManagerFactory trust = TrustManagerFactory.getInstance(
                    TrustManagerFactory.getDefaultAlgorithm());
            trust.init(store);
            SSLContext ssl = SSLContext.getInstance("TLS");
            ssl.init(null, trust.getTrustManagers(), null);
            client = HttpClient.newBuilder().sslContext(ssl).build();
        } catch (Exception failure) {
            throw new IllegalStateException("Could not trust disposable HTTPS certificate", failure);
        }
        user = UUID.randomUUID();
        username = "login" + user.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,"
                + "must_change_password) VALUES (?,?,?,'مستخدم اختبار',?,false)",
                user, username, username, passwords.hash("Initial-Pass-2026!".toCharArray()));
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='EMPLOYEE'", UUID.randomUUID(), user);
    }

    @AfterEach
    void removeTestUser() {
        if (user != null) {
            DisposableDatabaseGuard.verifyEnvironmentAndServer();
            jdbc.update("DELETE FROM user_role WHERE user_id=?", user);
            jdbc.update("DELETE FROM app_user WHERE id=?", user);
        }
    }

    private URI uri(String path) { return URI.create("https://127.0.0.1:" + port + path); }

    private HttpResponse<String> get(String path, String cookie) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).GET();
        if (cookie != null) request.header("Cookie", cookie);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<InputStream> getStream(String path, String cookie) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).GET();
        if (cookie != null) request.header("Cookie", cookie);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    private HttpResponse<String> post(String path, String cookie, String csrf,
            String contentType, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", contentType)
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (cookie != null) request.header("Cookie", cookie);
        if (csrf != null) request.header("X-CSRF-TOKEN", csrf);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test void authenticatedWorkstationNoticesExposeOnlySanitizedStates() throws Exception {
        assertEquals(401, get("/api/v1/system/notices", null).statusCode());
        HttpResponse<String> csrf = get("/api/v1/auth/csrf", null);
        HttpResponse<String> login = post("/api/v1/auth/login", sessionCookie(csrf),
                token(csrf), "application/json", json("Initial-Pass-2026!"));
        assertEquals(200, login.statusCode(), login.body());
        HttpResponse<String> notices = get("/api/v1/system/notices", sessionCookie(login));
        assertEquals(200, notices.statusCode(), notices.body());
        assertTrue(notices.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        assertTrue(notices.body().contains("storageLevel"));
        assertTrue(notices.body().contains("clockAnomalyCode"));
        assertFalse(notices.body().contains("diskTotalBytes"));
        assertFalse(notices.body().contains("private-owner"));
    }

    @Test void eventStreamRejectsAuthenticatedAccountsWithoutBusinessReadGrants()
            throws Exception {
        HttpResponse<String> csrf = get("/api/v1/auth/csrf", null);
        HttpResponse<String> login = post("/api/v1/auth/login", sessionCookie(csrf),
                token(csrf), "application/json", json("Initial-Pass-2026!"));
        assertEquals(200, login.statusCode(), login.body());
        jdbc.update("DELETE FROM user_role WHERE user_id=?", user);
        HttpResponse<String> response = get("/api/v1/events", sessionCookie(login));
        assertEquals(403, response.statusCode(), response.body());
        assertFalse(response.body().contains("highWater"));
    }

    private HttpResponse<String> command(String method, String path, String cookie,
            String csrf, String version, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) request.header("Content-Type", "application/json");
        if (cookie != null) request.header("Cookie", cookie);
        if (csrf != null) request.header("X-CSRF-TOKEN", csrf);
        if (version != null) request.header("If-Match", version);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test void dashboardHttpRoutesRequireSessionAndPersistVersionedChoices() throws Exception {
        assertEquals(401, get("/api/v1/dashboard", null).statusCode());
        HttpResponse<String> csrf = get("/api/v1/auth/csrf", null);
        HttpResponse<String> login = post("/api/v1/auth/login", sessionCookie(csrf),
                token(csrf), "application/json", json("Initial-Pass-2026!"));
        assertEquals(200, login.statusCode(), login.body());
        String cookie = sessionCookie(login);
        HttpResponse<String> read = get("/api/v1/dashboard", cookie);
        assertEquals(200, read.statusCode(), read.body());
        assertTrue(read.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        var data = mapper.readTree(read.body());
        assertEquals(15, data.get("availableMetrics").size());
        assertEquals(6, data.get("selectedKeys").size());
        String selection = mapper.writeValueAsString(Map.of("metricKeys", data.get("selectedKeys")));
        String freshCsrf = token(get("/api/v1/auth/csrf", cookie));
        assertEquals(403, command("PUT", "/api/v1/dashboard/preferences", cookie,
                null, "\"0\"", selection).statusCode());
        HttpResponse<String> saved = command("PUT", "/api/v1/dashboard/preferences", cookie,
                freshCsrf, "\"0\"", selection);
        assertEquals(200, saved.statusCode(), saved.body());
        assertEquals(1, mapper.readTree(saved.body()).get("preferencesVersion").asInt());
        assertEquals(409, command("PUT", "/api/v1/dashboard/preferences", cookie,
                freshCsrf, "\"0\"", selection).statusCode());
    }

    @Test
    void stagedMultipartNeedsCsrfAndOnlyItsUploaderCanCancel() throws Exception {
        HttpResponse<String> anonymous = get("/api/v1/auth/csrf", null);
        HttpResponse<String> login = post("/api/v1/auth/login", sessionCookie(anonymous),
                token(anonymous), "application/json", json("Initial-Pass-2026!"));
        assertEquals(200, login.statusCode(), login.body());
        String ownerCookie = sessionCookie(login);
        String ownerCsrf = token(get("/api/v1/auth/csrf", ownerCookie));
        String boundary = "rowaduploadtest";
        String body = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"design.pdf\"\r\n"
                + "Content-Type: application/pdf\r\n\r\n%PDF-1.7\nTest design\r\n"
                + "--" + boundary + "--\r\n";
        String media = "multipart/form-data; boundary=" + boundary;
        HttpResponse<String> noCsrf = post("/api/v1/uploads", ownerCookie, null, media, body);
        assertEquals(403, noCsrf.statusCode(), noCsrf.body());
        assertTrue(noCsrf.body().contains("CSRF_INVALID"));
        HttpResponse<String> staged = post("/api/v1/uploads", ownerCookie, ownerCsrf,
                media, body);
        assertEquals(201, staged.statusCode(), staged.body());
        var parsed = mapper.readTree(staged.body());
        UUID id = UUID.fromString(parsed.get("uploadId").asText());
        assertEquals("STAGED", parsed.get("status").asText());
        assertEquals("STAGED", jdbc.queryForObject(
                "SELECT state FROM temporary_upload WHERE id=?", String.class, id));
        assertEquals(user, jdbc.queryForObject(
                "SELECT uploader_id FROM temporary_upload WHERE id=?", UUID.class, id));

        UUID other = UUID.randomUUID();
        String otherName = "uploadother" + other.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'موظف آخر',?,false)",
                other, otherName, otherName, passwords.hash("Other-Pass-2026!".toCharArray()));
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='EMPLOYEE'", UUID.randomUUID(), other);
        try {
            HttpResponse<String> csrf = get("/api/v1/auth/csrf", null);
            HttpResponse<String> otherLogin = post("/api/v1/auth/login", sessionCookie(csrf),
                    token(csrf), "application/json", "{\"username\":\"" + otherName
                    + "\",\"password\":\"Other-Pass-2026!\"}");
            assertEquals(200, otherLogin.statusCode(), otherLogin.body());
            String otherCookie = sessionCookie(otherLogin);
            String otherCsrf = token(get("/api/v1/auth/csrf", otherCookie));
            HttpResponse<String> stolen = command("DELETE", "/api/v1/uploads/" + id,
                    otherCookie, otherCsrf, null, null);
            assertEquals(404, stolen.statusCode(), stolen.body());
            assertEquals("STAGED", jdbc.queryForObject(
                    "SELECT state FROM temporary_upload WHERE id=?", String.class, id));
        } finally {
            HttpResponse<String> deleted = command("DELETE", "/api/v1/uploads/" + id,
                    ownerCookie, ownerCsrf, null, null);
            assertEquals(204, deleted.statusCode(), deleted.body());
            jdbc.update("DELETE FROM user_role WHERE user_id=?", other);
            jdbc.update("DELETE FROM app_user WHERE id=?", other);
        }
        assertEquals(0L, jdbc.queryForObject(
                "SELECT count(*) FROM temporary_upload WHERE id=?", Long.class, id));
    }

    private String sessionCookie(HttpResponse<?> response) {
        String header = response.headers().allValues("Set-Cookie").stream()
                .filter(value -> value.startsWith("SESSION=")).findFirst().orElseThrow();
        assertTrue(header.contains("Secure"), header);
        assertTrue(header.contains("HttpOnly"), header);
        assertTrue(header.contains("SameSite=Lax"), header);
        return header.substring(0, header.indexOf(';'));
    }

    private String sessionId(String cookie) {
        String raw = cookie.substring("SESSION=".length());
        try { return new String(Base64.getDecoder().decode(raw), StandardCharsets.UTF_8); }
        catch (IllegalArgumentException notEncoded) { return raw; }
    }

    private String token(HttpResponse<String> csrfResponse) throws Exception {
        assertEquals(200, csrfResponse.statusCode(), csrfResponse.body());
        @SuppressWarnings("unchecked") Map<String, Object> body = mapper.readValue(csrfResponse.body(), Map.class);
        assertEquals("X-CSRF-TOKEN", body.get("headerName"));
        return body.get("token").toString();
    }

    private String json(String password) {
        return "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}";
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void save(Session session) { ((SessionRepository) sessions).save(session); }

    @Test
    void documentPdfUrlsRequireCurrentSessionAndReachScopedReadHandler() throws Exception {
        UUID absent = UUID.randomUUID();
        String invoicePath = "/api/v1/invoices/" + absent + "/pdf";
        String receiptPath = "/api/v1/receipts/" + absent + "/pdf";
        assertEquals(401, get(invoicePath, null).statusCode());
        assertEquals(401, get(receiptPath, null).statusCode());

        HttpResponse<String> csrf = get("/api/v1/auth/csrf", null);
        String anonymousCookie = sessionCookie(csrf);
        HttpResponse<String> login = post("/api/v1/auth/login", anonymousCookie,
                token(csrf), "application/json", json("Initial-Pass-2026!"));
        assertEquals(200, login.statusCode(), login.body());
        String cookie = sessionCookie(login);
        assertEquals(404, get(invoicePath, cookie).statusCode());
        assertEquals(404, get(receiptPath, cookie).statusCode());
        assertEquals(404, get("/api/v1/invoices/" + absent + "/render", cookie).statusCode());

        String authToken = token(get("/api/v1/auth/csrf", cookie));
        assertEquals(204, post("/api/v1/auth/logout", cookie, authToken,
                "application/json", "{}").statusCode());
        assertEquals(401, get(invoicePath, cookie).statusCode());
    }

    @Test
    void invoiceIssuePostReachesAuthorizedServiceInsteadOfSecurityDenyAll() throws Exception {
        String path = "/api/v1/orders/" + UUID.randomUUID() + "/invoice";
        assertEquals(403, post(path, null, null, "application/json", "{}").statusCode());
        HttpResponse<String> csrf = get("/api/v1/auth/csrf", null);
        HttpResponse<String> login = post("/api/v1/auth/login", sessionCookie(csrf),
                token(csrf), "application/json", json("Initial-Pass-2026!"));
        assertEquals(200, login.statusCode(), login.body());
        String cookie = sessionCookie(login);
        String authToken = token(get("/api/v1/auth/csrf", cookie));
        HttpRequest issue = HttpRequest.newBuilder(uri(path))
                .header("Cookie", cookie).header("X-CSRF-TOKEN", authToken)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        HttpResponse<String> response = client.send(issue, HttpResponse.BodyHandlers.ofString());
        assertEquals(404, response.statusCode(), response.body());
        assertTrue(response.body().contains("NOT_FOUND"), response.body());
    }

    @Test
    void csrfLoginRotationPasswordChangeAndLogout() throws Exception {
        HttpResponse<String> csrf = get("/api/v1/auth/csrf", null);
        String anonymousCookie = sessionCookie(csrf);
        String anonymousToken = token(csrf);
        HttpResponse<String> missing = post("/api/v1/auth/login", anonymousCookie, null,
                "application/json", json("Initial-Pass-2026!"));
        assertEquals(403, missing.statusCode());
        assertTrue(missing.body().contains("CSRF_INVALID"));

        HttpResponse<String> bad = post("/api/v1/auth/login", anonymousCookie,
                anonymousToken, "application/json", json("Wrong-Pass-2026!"));
        assertEquals(401, bad.statusCode());
        assertTrue(bad.body().contains("BAD_CREDENTIALS"));

        HttpResponse<String> login = post("/api/v1/auth/login", anonymousCookie,
                anonymousToken, "application/json", json("Initial-Pass-2026!"));
        assertEquals(200, login.statusCode(), login.body());
        String authenticatedCookie = sessionCookie(login);
        assertNotEquals(anonymousCookie, authenticatedCookie);
        assertTrue(login.body().contains(username));
        String id = sessionId(authenticatedCookie);
        assertEquals(3600, jdbc.queryForObject("SELECT max_inactive_interval FROM spring_session "
                + "WHERE session_id=?", Integer.class, id));
        assertEquals(200, get("/api/v1/auth/me", authenticatedCookie).statusCode());

        HttpResponse<String> staleCsrf = post("/api/v1/auth/logout", authenticatedCookie,
                anonymousToken, "application/json", "{}");
        assertEquals(403, staleCsrf.statusCode());
        String authToken = token(get("/api/v1/auth/csrf", authenticatedCookie));
        HttpResponse<String> multipart = post("/api/v1/uploads", authenticatedCookie,
                null, "multipart/form-data; boundary=rowadtest", "--rowadtest--");
        assertEquals(403, multipart.statusCode());
        assertTrue(multipart.body().contains("CSRF_INVALID"));
        HttpResponse<String> multipartWithCsrf = post("/api/v1/uploads", authenticatedCookie,
                authToken, "multipart/form-data; boundary=rowadtest", "--rowadtest--");
        assertEquals(400, multipartWithCsrf.statusCode());
        assertTrue(multipartWithCsrf.body().contains("MALFORMED_REQUEST"));

        HttpResponse<String> change = post("/api/v1/auth/change-password", authenticatedCookie,
                authToken, "application/json", "{\"currentPassword\":\"Initial-Pass-2026!\","
                + "\"newPassword\":\"Replacement-Pass-2026!\"}");
        assertEquals(204, change.statusCode(), change.body());
        assertEquals(401, get("/api/v1/auth/me", authenticatedCookie).statusCode());
        HttpResponse<String> nextCsrf = get("/api/v1/auth/csrf", null);
        String nextCookie = sessionCookie(nextCsrf);
        String nextToken = token(nextCsrf);
        assertEquals(401, post("/api/v1/auth/login", nextCookie, nextToken,
                "application/json", json("Initial-Pass-2026!")).statusCode());
        HttpResponse<String> relogin = post("/api/v1/auth/login", nextCookie,
                nextToken, "application/json", json("Replacement-Pass-2026!"));
        assertEquals(200, relogin.statusCode(), relogin.body());
        String reloginCookie = sessionCookie(relogin);
        String logoutToken = token(get("/api/v1/auth/csrf", reloginCookie));
        assertEquals(204, post("/api/v1/auth/logout", reloginCookie, logoutToken,
                "application/json", "{}").statusCode());
        assertEquals(401, get("/api/v1/auth/me", reloginCookie).statusCode());
    }

    @Test
    void backgroundTrafficDoesNotRenewHumanOrAbsoluteDeadline() throws Exception {
        HttpResponse<String> csrf = get("/api/v1/auth/csrf", null);
        String cookie = sessionCookie(csrf);
        HttpResponse<String> login = post("/api/v1/auth/login", cookie, token(csrf),
                "application/json", json("Initial-Pass-2026!"));
        assertEquals(200, login.statusCode(), login.body());
        cookie = sessionCookie(login);
        String id = sessionId(cookie);
        Session stored = sessions.findById(id);
        assertNotNull(stored);
        long nearIdle = System.currentTimeMillis() - 59 * 60_000L;
        stored.setAttribute(SessionPolicy.HUMAN_AT, nearIdle);
        save(stored);
        HttpResponse<InputStream> stream = getStream("/api/v1/events", cookie);
        assertEquals(200, stream.statusCode());
        assertTrue(stream.headers().firstValue("content-type").orElse("")
                .contains("text/event-stream"));
        stream.body().close();
        Session afterHeartbeat = sessions.findById(id);
        assertNotNull(afterHeartbeat);
        assertEquals(Long.valueOf(nearIdle), afterHeartbeat.getAttribute(SessionPolicy.HUMAN_AT));
        stored = sessions.findById(id);
        stored.setAttribute(SessionPolicy.HUMAN_AT, System.currentTimeMillis() - 60 * 60_000L);
        save(stored);
        assertEquals(401, get("/api/v1/events", cookie).statusCode());

        HttpResponse<String> nextCsrf = get("/api/v1/auth/csrf", null);
        HttpResponse<String> nextLogin = post("/api/v1/auth/login", sessionCookie(nextCsrf),
                token(nextCsrf), "application/json", json("Initial-Pass-2026!"));
        assertEquals(200, nextLogin.statusCode(), nextLogin.body());
        String nextCookie = sessionCookie(nextLogin);
        String nextId = sessionId(nextCookie);
        Session absolute = sessions.findById(nextId);
        assertNotNull(absolute);
        absolute.setAttribute(SessionPolicy.LOGIN_AT, System.currentTimeMillis() - 12 * 60 * 60_000L);
        save(absolute);
        assertEquals(401, get("/api/v1/auth/me", nextCookie).statusCode());
    }

    @Test
    void forcedInitialCredentialOnlyOpensPasswordChange() throws Exception {
        jdbc.update("UPDATE app_user SET must_change_password=true, "
                + "temporary_credential_expires_at=clock_timestamp() + INTERVAL '1 hour' "
                + "WHERE id=?", user);
        HttpResponse<String> csrf = get("/api/v1/auth/csrf", null);
        HttpResponse<String> login = post("/api/v1/auth/login", sessionCookie(csrf), token(csrf),
                "application/json", json("Initial-Pass-2026!"));
        assertEquals(200, login.statusCode(), login.body());
        assertTrue(login.body().contains("\"mustChangePassword\":true"));
        assertTrue(login.body().contains("\"permissions\":[]"));
        String cookie = sessionCookie(login);
        String csrfToken = token(get("/api/v1/auth/csrf", cookie));
        HttpResponse<String> weak = post("/api/v1/auth/change-password", cookie,
                csrfToken, "application/json", "{\"currentPassword\":\"Initial-Pass-2026!\","
                + "\"newPassword\":\"abcdefgh1\"}");
        assertEquals(422, weak.statusCode(), weak.body());
        assertTrue(weak.body().contains("PASSWORD_INVALID"), weak.body());
        assertTrue(Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT must_change_password FROM app_user WHERE id=?", Boolean.class, user)));
        HttpResponse<String> change = post("/api/v1/auth/change-password", cookie,
                csrfToken, "application/json", "{\"currentPassword\":\"Initial-Pass-2026!\","
                + "\"newPassword\":\"Abcdefg1\"}");
        assertEquals(204, change.statusCode(), change.body());
        assertEquals(401, get("/api/v1/auth/me", cookie).statusCode());
        assertFalse(Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT must_change_password FROM app_user WHERE id=?", Boolean.class, user)));
    }

    @Test
    void failedLoginsThrottleUsernameAndIpWithoutAccountEnumeration() throws Exception {
        HttpResponse<String> csrf = get("/api/v1/auth/csrf", null);
        String cookie = sessionCookie(csrf);
        String csrfToken = token(csrf);
        for (int attempt = 0; attempt < 5; attempt++) {
            HttpResponse<String> wrong = post("/api/v1/auth/login", cookie, csrfToken,
                    "application/json", json("Wrong-Pass-2026!"));
            assertEquals(401, wrong.statusCode(), wrong.body());
            assertTrue(wrong.body().contains("BAD_CREDENTIALS"));
        }
        HttpResponse<String> limited = post("/api/v1/auth/login", cookie, csrfToken,
                "application/json", json("Initial-Pass-2026!"));
        assertEquals(429, limited.statusCode(), limited.body());
        assertTrue(limited.body().contains("LOGIN_THROTTLED"));
        HttpResponse<String> unknown = post("/api/v1/auth/login", cookie, csrfToken,
                "application/json", "{\"username\":\"notfound" + user.toString().replace("-", "")
                + "\",\"password\":\"Wrong-Pass-2026!\"}");
        assertEquals(401, unknown.statusCode(), unknown.body());
        assertTrue(unknown.body().contains("BAD_CREDENTIALS"));

        MockHttpServletRequest ip = new MockHttpServletRequest();
        ip.setRemoteAddr("10.77.14.22");
        for (int attempt = 0; attempt < LoginThrottle.IP_LIMIT; attempt++) {
            throttle.failure("unknown-" + attempt + "-" + user, ip);
        }
        assertEquals("LOGIN_THROTTLED", assertThrows(
                com.rowad.operations.BusinessRuleException.class,
                () -> throttle.check("different-unknown-" + user, ip)).code());
        MockHttpServletRequest otherIp = new MockHttpServletRequest();
        otherIp.setRemoteAddr("10.77.14.23");
        assertDoesNotThrow(() -> throttle.check("different-unknown-" + user, otherIp));
    }

    @Test void rotatingUntrustedForwardingHeadersCannotBypassTheRealIpLimit() throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        jdbc.update("DELETE FROM login_throttle");
        try {
            var csrf = get("/api/v1/auth/csrf", null);
            for (int attempt = 0; attempt < 31; attempt++) {
                String address = "203.0.113." + (attempt + 1);
                var request = HttpRequest.newBuilder(uri("/api/v1/auth/login"))
                        .header("Content-Type", "application/json")
                        .header("Cookie", sessionCookie(csrf)).header("X-CSRF-TOKEN", token(csrf))
                        .header("Forwarded", "for=" + address + ";proto=http;host=attacker.invalid")
                        .header("X-Real-IP", address).header("X-Forwarded-For", address)
                        .header("X-Forwarded-Proto", "http").header("X-Forwarded-Host", "attacker.invalid")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"username\":\"spoof_" + attempt
                                + "\",\"password\":\"Wrong-Pass-2026!\"}")).build();
                var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                assertEquals(attempt < 30 ? 401 : 429, response.statusCode(), response.body());
            }
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM login_throttle WHERE scope='IP'", Integer.class));
        } finally { jdbc.update("DELETE FROM login_throttle"); }
    }

    @Test
    void managerResetRevokesCookiesAndStreamingLeaseAndTemporaryPasswordIsSingleUse()
            throws Exception {
        UUID managerId = UUID.randomUUID();
        String managerName = "mgr" + managerId.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'مدير اختبار',?,false)",
                managerId, managerName, managerName,
                passwords.hash("Manager-Pass-2026!".toCharArray()));
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='SYSTEM_MANAGER'", UUID.randomUUID(), managerId);
        try {
            HttpResponse<String> firstCsrf = get("/api/v1/auth/csrf", null);
            HttpResponse<String> firstLogin = post("/api/v1/auth/login", sessionCookie(firstCsrf),
                    token(firstCsrf), "application/json", json("Initial-Pass-2026!"));
            assertEquals(200, firstLogin.statusCode(), firstLogin.body());
            String firstCookie = sessionCookie(firstLogin);
            HttpResponse<String> secondCsrf = get("/api/v1/auth/csrf", null);
            HttpResponse<String> secondLogin = post("/api/v1/auth/login", sessionCookie(secondCsrf),
                    token(secondCsrf), "application/json", json("Initial-Pass-2026!"));
            assertEquals(200, secondLogin.statusCode(), secondLogin.body());
            String secondCookie = sessionCookie(secondLogin);
            String employeeToken = token(get("/api/v1/auth/csrf", firstCookie));
            assertEquals(403, post("/api/v1/admin/users/" + user + "/reset-password",
                    firstCookie, employeeToken, "application/json", "{}").statusCode());
            AtomicBoolean streamClosed = new AtomicBoolean();
            AutoCloseable lease = revocations.register(new SessionActor(user, 0),
                    () -> streamClosed.set(true));

            HttpResponse<String> managerCsrf = get("/api/v1/auth/csrf", null);
            String managerJson = "{\"username\":\"" + managerName
                    + "\",\"password\":\"Manager-Pass-2026!\"}";
            HttpResponse<String> managerLogin = post("/api/v1/auth/login",
                    sessionCookie(managerCsrf), token(managerCsrf), "application/json", managerJson);
            assertEquals(200, managerLogin.statusCode(), managerLogin.body());
            String managerCookie = sessionCookie(managerLogin);
            String managerToken = token(get("/api/v1/auth/csrf", managerCookie));
            assertEquals(403, post("/api/v1/admin/users/" + user + "/reset-password",
                    managerCookie, null, "application/json", "{}").statusCode());
            HttpResponse<String> reset = post("/api/v1/admin/users/" + user + "/reset-password",
                    managerCookie, managerToken, "application/json", "{}");
            assertEquals(200, reset.statusCode(), reset.body());
            assertTrue(reset.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
            @SuppressWarnings("unchecked") Map<String, Object> payload = mapper.readValue(reset.body(), Map.class);
            String temporary = payload.get("temporaryPassword").toString();
            assertTrue(temporary.length() >= 32);
            assertTrue(streamClosed.get());
            lease.close();
            assertEquals(401, get("/api/v1/auth/me", firstCookie).statusCode());
            assertEquals(401, get("/api/v1/events", secondCookie).statusCode());
            assertEquals(401, get("/api/v1/files/not-yet-implemented", firstCookie).statusCode());

            HttpResponse<String> temporaryCsrf = get("/api/v1/auth/csrf", null);
            HttpResponse<String> temporaryLogin = post("/api/v1/auth/login",
                    sessionCookie(temporaryCsrf), token(temporaryCsrf), "application/json",
                    json(temporary));
            assertEquals(200, temporaryLogin.statusCode(), temporaryLogin.body());
            assertTrue(temporaryLogin.body().contains("\"mustChangePassword\":true"));
            HttpResponse<String> replayCsrf = get("/api/v1/auth/csrf", null);
            assertEquals(401, post("/api/v1/auth/login", sessionCookie(replayCsrf),
                    token(replayCsrf), "application/json", json(temporary)).statusCode());
            String temporaryCookie = sessionCookie(temporaryLogin);
            String changeToken = token(get("/api/v1/auth/csrf", temporaryCookie));
            assertEquals(204, post("/api/v1/auth/change-password", temporaryCookie,
                    changeToken, "application/json", "{\"currentPassword\":\"" + temporary
                    + "\",\"newPassword\":\"After-Reset-2026!\"}").statusCode());
            assertEquals(401, get("/api/v1/auth/me", temporaryCookie).statusCode());
        } finally {
            jdbc.update("DELETE FROM user_role WHERE user_id = ?", managerId);
            jdbc.update("DELETE FROM app_user WHERE id = ?", managerId);
        }
    }

    @Test
    void managerCanCreateMultipleRolesEditAndSafelyDeleteOrDeactivateViaApi() throws Exception {
        UUID managerId = UUID.randomUUID();
        String managerName = "adm" + managerId.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'مدير اختبار',?,false)",
                managerId, managerName, managerName,
                passwords.hash("Manager-Pass-2026!".toCharArray()));
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='SYSTEM_MANAGER'", UUID.randomUUID(), managerId);
        UUID employeeRole = jdbc.queryForObject("SELECT id FROM app_role WHERE code='EMPLOYEE'",
                UUID.class);
        UUID cashierRole = jdbc.queryForObject("SELECT id FROM app_role WHERE code='CASHIER'",
                UUID.class);
        UUID first = null;
        UUID referenced = null;
        try {
            HttpResponse<String> managerCsrf = get("/api/v1/auth/csrf", null);
            HttpResponse<String> managerLogin = post("/api/v1/auth/login",
                    sessionCookie(managerCsrf), token(managerCsrf), "application/json",
                    "{\"username\":\"" + managerName + "\",\"password\":\"Manager-Pass-2026!\"}");
            assertEquals(200, managerLogin.statusCode(), managerLogin.body());
            String managerCookie = sessionCookie(managerLogin);
            String managerToken = token(get("/api/v1/auth/csrf", managerCookie));
            assertEquals(200, get("/api/v1/admin/roles", managerCookie).statusCode());
            assertEquals(409, command("DELETE", "/api/v1/admin/users/" + managerId,
                    managerCookie, managerToken, "\"0\"", null).statusCode());

            HttpResponse<String> employeeCsrf = get("/api/v1/auth/csrf", null);
            HttpResponse<String> employeeLogin = post("/api/v1/auth/login",
                    sessionCookie(employeeCsrf), token(employeeCsrf), "application/json",
                    json("Initial-Pass-2026!"));
            assertEquals(200, employeeLogin.statusCode(), employeeLogin.body());
            String employeeCookie = sessionCookie(employeeLogin);
            String employeeToken = token(get("/api/v1/auth/csrf", employeeCookie));
            assertEquals(403, get("/api/v1/admin/users", employeeCookie).statusCode());
            assertEquals(403, command("POST", "/api/v1/admin/users", employeeCookie,
                    employeeToken, null, "{}").statusCode());

            String firstName = "Staff" + UUID.randomUUID().toString().replace("-", "");
            String firstPayload = "{\"username\":\"\\u00a0" + firstName + "\\u00a0\","
                    + "\"displayName\":\"أحمد اختبار\",\"roleIds\":[\""
                    + employeeRole + "\",\"" + cashierRole + "\"]}";
            HttpResponse<String> created = command("POST", "/api/v1/admin/users",
                    managerCookie, managerToken, null, firstPayload);
            assertEquals(201, created.statusCode(), created.body());
            assertFalse(created.body().contains("passwordHash"));
            @SuppressWarnings("unchecked") Map<String, Object> createdBody =
                    mapper.readValue(created.body(), Map.class);
            @SuppressWarnings("unchecked") Map<String, Object> firstUser =
                    (Map<String, Object>) createdBody.get("user");
            first = UUID.fromString(firstUser.get("id").toString());
            assertEquals(firstName, firstUser.get("username"));
            assertEquals(2, ((java.util.List<?>) firstUser.get("roleIds")).size());
            assertNotNull(createdBody.get("temporaryPassword"));
            HttpResponse<String> staffCsrf = get("/api/v1/auth/csrf", null);
            HttpResponse<String> staffLogin = post("/api/v1/auth/login",
                    sessionCookie(staffCsrf), token(staffCsrf), "application/json",
                    "{\"username\":\"" + firstName + "\",\"password\":\""
                    + createdBody.get("temporaryPassword") + "\"}");
            assertEquals(200, staffLogin.statusCode(), staffLogin.body());
            String staffCookie = sessionCookie(staffLogin);
            assertEquals(409, command("POST", "/api/v1/admin/users", managerCookie,
                    managerToken, null, firstPayload.replace(firstName,
                            firstName.toLowerCase(java.util.Locale.ROOT))).statusCode());
            assertTrue(get("/api/v1/admin/users?search=" + firstName + "&size=25&page=0",
                    managerCookie).body().contains(first.toString()));

            String path = "/api/v1/admin/users/" + first;
            String changed = "{\"displayName\":\"أحمد المعدل\",\"roleIds\":[\""
                    + employeeRole + "\"]}";
            assertEquals(400, command("PATCH", path, managerCookie, managerToken,
                    null, changed).statusCode());
            assertEquals(409, command("PATCH", path, managerCookie, managerToken,
                    "\"999\"", changed).statusCode());
            HttpResponse<String> patched = command("PATCH", path, managerCookie, managerToken,
                    "\"" + firstUser.get("version") + "\"", changed);
            assertEquals(200, patched.statusCode(), patched.body());
            assertEquals(401, get("/api/v1/auth/me", staffCookie).statusCode());
            @SuppressWarnings("unchecked") Map<String, Object> patchedBody =
                    mapper.readValue(patched.body(), Map.class);
            @SuppressWarnings("unchecked") Map<String, Object> patchedUser =
                    (Map<String, Object>) patchedBody.get("user");
            assertEquals(1, ((java.util.List<?>) patchedUser.get("roleIds")).size());
            assertEquals(204, command("DELETE", path, managerCookie, managerToken,
                    "\"" + patchedUser.get("version") + "\"", null).statusCode());
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM app_user WHERE id=?",
                    Integer.class, first));
            first = null;

            String secondName = "linked" + UUID.randomUUID().toString().replace("-", "");
            HttpResponse<String> linked = command("POST", "/api/v1/admin/users",
                    managerCookie, managerToken, null,
                    "{\"username\":\"" + secondName + "\",\"displayName\":\"موظف مرتبط\","
                    + "\"roleIds\":[\"" + employeeRole + "\"]}");
            assertEquals(201, linked.statusCode(), linked.body());
            @SuppressWarnings("unchecked") Map<String, Object> linkedBody =
                    mapper.readValue(linked.body(), Map.class);
            @SuppressWarnings("unchecked") Map<String, Object> linkedUser =
                    (Map<String, Object>) linkedBody.get("user");
            referenced = UUID.fromString(linkedUser.get("id").toString());
            jdbc.update("INSERT INTO domain_event(event_type,entity_id,entity_version,"
                    + "owner_user_id,recipient_scope) VALUES ('TEST_EVENT',?,0,?,'OWNER')",
                    UUID.randomUUID(), referenced);
            HttpResponse<String> linkedCsrf = get("/api/v1/auth/csrf", null);
            HttpResponse<String> linkedLogin = post("/api/v1/auth/login",
                    sessionCookie(linkedCsrf), token(linkedCsrf), "application/json",
                    "{\"username\":\"" + secondName + "\",\"password\":\""
                    + linkedBody.get("temporaryPassword") + "\"}");
            assertEquals(200, linkedLogin.statusCode(), linkedLogin.body());
            String linkedCookie = sessionCookie(linkedLogin);
            assertEquals(204, command("DELETE", "/api/v1/admin/users/" + referenced,
                    managerCookie, managerToken, "\"" + linkedUser.get("version") + "\"",
                    null).statusCode());
            assertFalse(Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT active FROM app_user WHERE id=?", Boolean.class, referenced)));
            assertEquals(401, get("/api/v1/auth/me", linkedCookie).statusCode());
            long disabledVersion = jdbc.queryForObject(
                    "SELECT version FROM app_user WHERE id=?", Long.class, referenced);
            HttpResponse<String> reactivated = command("PATCH",
                    "/api/v1/admin/users/" + referenced, managerCookie, managerToken,
                    "\"" + disabledVersion + "\"", "{\"active\":true}");
            assertEquals(200, reactivated.statusCode(), reactivated.body());
            assertTrue(reactivated.body().contains("temporaryPassword"));
            assertTrue(Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT active FROM app_user WHERE id=?", Boolean.class, referenced)));
        } finally {
            if (first != null) {
                jdbc.update("DELETE FROM user_role WHERE user_id=?", first);
                jdbc.update("DELETE FROM app_user WHERE id=?", first);
            }
            if (referenced != null) {
                jdbc.update("DELETE FROM domain_event WHERE owner_user_id=?", referenced);
                jdbc.update("DELETE FROM user_role WHERE user_id=?", referenced);
                jdbc.update("DELETE FROM app_user WHERE id=?", referenced);
            }
            jdbc.update("DELETE FROM user_role WHERE user_id=?", managerId);
            jdbc.update("DELETE FROM app_user WHERE id=?", managerId);
        }
    }

    @Test
    void catalogHttpListsOnlySelectableItemsForEmployee() throws Exception {
        UUID active = UUID.randomUUID();
        UUID inactive = UUID.randomUUID();
        UUID printing = UUID.fromString("00000000-0000-4000-8000-000000000001");
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'عنصر متاح للاختبار',?,'PRODUCT','قطعة',7.25,true)", active, printing);
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,'عنصر معطل للاختبار',?,'PRODUCT','قطعة',NULL,false)", inactive, printing);
        try {
            assertEquals(401, get("/api/v1/catalog/items", null).statusCode());
            HttpResponse<String> csrf = get("/api/v1/auth/csrf", null);
            HttpResponse<String> login = post("/api/v1/auth/login", sessionCookie(csrf),
                    token(csrf), "application/json", json("Initial-Pass-2026!"));
            assertEquals(200, login.statusCode(), login.body());
            String cookie = sessionCookie(login);
            HttpResponse<String> listed = get("/api/v1/catalog/items?search=%D8%B9%D9%86%D8%B5%D8%B1", cookie);
            assertEquals(200, listed.statusCode(), listed.body());
            @SuppressWarnings("unchecked") Map<String, Object> page = mapper.readValue(listed.body(), Map.class);
            @SuppressWarnings("unchecked") java.util.List<Map<String, Object>> items =
                    (java.util.List<Map<String, Object>>) page.get("items");
            assertTrue(items.stream().anyMatch(item -> active.toString().equals(item.get("id"))
                    && "7.25".equals(item.get("grossPrice"))));
            assertFalse(items.stream().anyMatch(item -> inactive.toString().equals(item.get("id"))));
            assertEquals(403, get("/api/v1/catalog/items?includeInactive=true", cookie).statusCode());
        } finally {
            jdbc.update("DELETE FROM catalog_item WHERE id IN (?,?)", active, inactive);
        }
    }

    @Test
    void roleAdministrationKeepsCustomGrantsOutsideProtectedManagerAuthority() throws Exception {
        UUID managerId = UUID.randomUUID();
        String managerName = "roles" + managerId.toString().replace("-", "");
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'مدير أدوار',?,false)",
                managerId, managerName, managerName,
                passwords.hash("Manager-Pass-2026!".toCharArray()));
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role "
                + "WHERE code='SYSTEM_MANAGER'", UUID.randomUUID(), managerId);
        UUID customId = null;
        try {
            HttpResponse<String> managerCsrf = get("/api/v1/auth/csrf", null);
            HttpResponse<String> managerLogin = post("/api/v1/auth/login",
                    sessionCookie(managerCsrf), token(managerCsrf), "application/json",
                    "{\"username\":\"" + managerName + "\",\"password\":\"Manager-Pass-2026!\"}");
            assertEquals(200, managerLogin.statusCode(), managerLogin.body());
            String managerCookie = sessionCookie(managerLogin);
            String managerToken = token(get("/api/v1/auth/csrf", managerCookie));
            assertEquals(200, get("/api/v1/catalog/items?includeInactive=true",
                    managerCookie).statusCode());
            assertEquals(422, command("POST", "/api/v1/admin/catalog/items",
                    managerCookie, managerToken, null, "{}").statusCode());

            HttpResponse<String> employeeCsrf = get("/api/v1/auth/csrf", null);
            HttpResponse<String> employeeLogin = post("/api/v1/auth/login",
                    sessionCookie(employeeCsrf), token(employeeCsrf), "application/json",
                    json("Initial-Pass-2026!"));
            assertEquals(200, employeeLogin.statusCode(), employeeLogin.body());
            String employeeCookie = sessionCookie(employeeLogin);
            String employeeToken = token(get("/api/v1/auth/csrf", employeeCookie));
            assertEquals(403, command("POST", "/api/v1/admin/catalog/items",
                    employeeCookie, employeeToken, null, "{}").statusCode());
            assertEquals(403, get("/api/v1/admin/roles", employeeCookie).statusCode());
            assertEquals(403, get("/api/v1/admin/permissions", employeeCookie).statusCode());
            assertEquals(403, command("POST", "/api/v1/admin/roles", employeeCookie,
                    employeeToken, null, "{}").statusCode());

            @SuppressWarnings("unchecked") java.util.List<Map<String, Object>> catalog =
                    mapper.readValue(get("/api/v1/admin/permissions", managerCookie).body(),
                            java.util.List.class);
            assertEquals(28, catalog.size());
            assertFalse(catalog.stream().anyMatch(item -> "orders.update.all".equals(item.get("key"))));
            String code = "CUSTOM_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12)
                    .toUpperCase(java.util.Locale.ROOT);
            String body = "{\"code\":\"" + code + "\",\"nameAr\":\"دور مخصص\","
                    + "\"descriptionAr\":\"اختبار الجمع\",\"permissionKeys\":["
                    + "\"tasks.start\",\"users.manage\",\"roles.manage\"]}";
            HttpResponse<String> created = command("POST", "/api/v1/admin/roles",
                    managerCookie, managerToken, null, body);
            assertEquals(201, created.statusCode(), created.body());
            @SuppressWarnings("unchecked") Map<String, Object> role = mapper.readValue(created.body(), Map.class);
            customId = UUID.fromString(role.get("id").toString());
            assertEquals(false, role.get("protectedRole"));
            assertEquals(409, command("POST", "/api/v1/admin/roles", managerCookie,
                    managerToken, null, body).statusCode());
            assertEquals(409, command("POST", "/api/v1/admin/roles", managerCookie,
                    managerToken, null, body.replace("\"tasks.start\"", "\"refunds.confirm\""))
                    .statusCode());
            assertEquals(422, command("POST", "/api/v1/admin/roles", managerCookie,
                    managerToken, null, body.replace("\"tasks.start\"", "\"orders.update.all\""))
                    .statusCode());

            jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",
                    UUID.randomUUID(), user, customId);
            HttpResponse<String> customCsrf = get("/api/v1/auth/csrf", null);
            HttpResponse<String> customLogin = post("/api/v1/auth/login",
                    sessionCookie(customCsrf), token(customCsrf), "application/json",
                    json("Initial-Pass-2026!"));
            assertEquals(200, customLogin.statusCode(), customLogin.body());
            String customCookie = sessionCookie(customLogin);
            String customToken = token(get("/api/v1/auth/csrf", customCookie));
            assertTrue(get("/api/v1/auth/me", customCookie).body().contains("tasks.start"));
            assertEquals(403, get("/api/v1/admin/roles", customCookie).statusCode());
            assertEquals(403, get("/api/v1/admin/users", customCookie).statusCode());
            assertEquals(403, command("POST", "/api/v1/admin/users", customCookie,
                    customToken, null, "{}").statusCode());

            String path = "/api/v1/admin/roles/" + customId;
            assertEquals(409, command("DELETE", path, managerCookie, managerToken,
                    "\"0\"", null).statusCode());
            String updated = "{\"nameAr\":\"دور معدل\",\"descriptionAr\":\"وصف عربي\","
                    + "\"permissionKeys\":[\"orders.read.all\",\"users.manage\","
                    + "\"roles.manage\"]}";
            assertEquals(400, command("PUT", path, managerCookie, managerToken,
                    null, updated).statusCode());
            assertEquals(409, command("PUT", path, managerCookie, managerToken,
                    "\"999\"", updated).statusCode());
            HttpResponse<String> changed = command("PUT", path, managerCookie, managerToken,
                    "\"0\"", updated);
            assertEquals(200, changed.statusCode(), changed.body());
            assertEquals(401, get("/api/v1/auth/me", customCookie).statusCode());
            @SuppressWarnings("unchecked") Map<String, Object> changedRole =
                    mapper.readValue(changed.body(), Map.class);
            assertEquals("دور معدل", changedRole.get("nameAr"));
            assertEquals(409, command("PUT", path, managerCookie, managerToken,
                    "\"0\"", updated).statusCode());
            assertEquals(409, command("DELETE", "/api/v1/admin/roles/"
                    + "00000000-0000-4000-8100-000000000003", managerCookie,
                    managerToken, "\"0\"", null).statusCode());

            jdbc.update("DELETE FROM user_role WHERE user_id=? AND role_id=?", user, customId);
            assertEquals(204, command("DELETE", path, managerCookie, managerToken,
                    "\"" + changedRole.get("version") + "\"", null).statusCode());
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM app_role WHERE id=?",
                    Integer.class, customId));
            customId = null;
        } finally {
            if (customId != null) {
                jdbc.update("DELETE FROM user_role WHERE role_id=?", customId);
                jdbc.update("DELETE FROM app_role WHERE id=?", customId);
            }
            jdbc.update("DELETE FROM user_role WHERE user_id=?", managerId);
            jdbc.update("DELETE FROM app_user WHERE id=?", managerId);
        }
    }
}

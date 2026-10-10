package com.rowad.identity;

import com.rowad.testing.DisposableDatabaseGuard;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

/** Synthetic identities stay in a new marked cluster. No production roster or
 * development identity/password is inferred. Identity writes use current flows. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_ACCOUNT_PROVISIONING_RUN_ID", matches = "[a-f0-9]{32}")
class ProductionAccountAdministrationApiTests {
    private static final String TLS_PASSWORD = "Manager-TLS-Test-2026!";
    private static Path root;
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordService passwords;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ObjectMapper json;
    private final List<Map<String,Object>> checks = new ArrayList<>();

    @DynamicPropertySource static void guardedFixture(DynamicPropertyRegistry properties) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        root = Path.of(System.getenv("ROWAD_ACCOUNT_PROVISIONING_ROOT")).toRealPath();
        assertEquals(Path.of("C:/RowadBuildCache/disposable/account-provisioning").toRealPath(), root.getParent());
        assertEquals(root.resolve("cluster"), Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath());
        assertEquals(System.getenv("ROWAD_ACCOUNT_PROVISIONING_RUN_ID"), Files.readString(root.resolve("ROWAD_ACCOUNT_PROVISIONING.marker")).trim());
        Path store = root.resolve("loopback.p12").toRealPath();
        properties.add("server.ssl.enabled", () -> true);
        properties.add("server.ssl.key-store", () -> store.toUri().toString());
        properties.add("server.ssl.key-store-type", () -> "PKCS12");
        properties.add("server.ssl.key-store-password", () -> TLS_PASSWORD);
    }

    @Test void currentAdministrationAndAdministratorLossUseNoDevelopmentRoster() throws Exception {
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM app_user", Integer.class));
        String run = System.getenv("ROWAD_ACCOUNT_PROVISIONING_RUN_ID");
        String firstName = "qualification_" + run.substring(0,8) + "_a";
        String secondName = "qualification_" + run.substring(0,8) + "_b";
        String staffName = "qualification_" + run.substring(0,8) + "_c";
        UUID managerRole = role("SYSTEM_MANAGER"), employeeRole = role("EMPLOYEE"), technicianRole = role("TECHNICIAN"), cashierRole = role("CASHIER");
        String initialSecret = secret(), firstSecret = secret(), secondSecret = secret(), staffSecret = secret();
        BootstrapManagerInitializer bootstrap = new BootstrapManagerInitializer(jdbc, transactions, passwords);
        UUID firstId = bootstrap.bootstrap(firstName, "تأهيل مدير أول معزول", initialSecret.toCharArray());
        HttpClient initial = login(firstName, initialSecret);
        status(get(initial, "/api/v1/admin/users"), 403);
        complete(initial, initialSecret, firstSecret);
        HttpClient first = login(firstName, firstSecret); usable(first);
        assertNotNull(jdbc.queryForObject("SELECT consumed_at FROM manager_bootstrap WHERE singleton_id=1", Object.class));
        checks.add(Map.of("name", "one-time-bootstrap-and-first-use", "state", "PASS", "firstUseAdminStatus", 403, "passwordChangeStatus", 204, "freshAdminStatus", 200));

        Map<String,Object> secondCreated = create(first, secondName, "تأهيل مدير إضافي معزول", List.of(managerRole));
        UUID secondId = id(secondCreated);
        String temporarySecond = secondCreated.get("temporaryPassword").toString();
        HttpClient secondInitial = login(secondName, temporarySecond);
        status(get(secondInitial, "/api/v1/admin/users"), 403); complete(secondInitial, temporarySecond, secondSecret);
        HttpClient second = login(secondName, secondSecret); usable(second);
        Map<String,Object> staffCreated = create(first, staffName, "تأهيل موظف معزول", List.of(employeeRole, technicianRole));
        UUID staffId = id(staffCreated);
        String temporaryStaff = staffCreated.get("temporaryPassword").toString();
        HttpClient staffInitial = login(staffName, temporaryStaff); complete(staffInitial, temporaryStaff, staffSecret);
        HttpClient staff = login(staffName, staffSecret);
        status(get(staff, "/api/v1/admin/users"), 403);
        long version = jdbc.queryForObject("SELECT version FROM app_user WHERE id=?", Long.class, staffId);
        status(send(first, "PATCH", "/api/v1/admin/users/" + staffId, Map.of("roleIds", List.of(employeeRole, cashierRole)), version), 200);
        status(get(staff, "/api/v1/auth/me"), 401);
        HttpClient updatedStaff = login(staffName, staffSecret); status(get(updatedStaff, "/api/v1/admin/users"), 403);
        Map<String,Set<String>> expected = Map.of(firstName, Set.of(managerRole.toString()), secondName, Set.of(managerRole.toString()), staffName, Set.of(employeeRole.toString(), cashierRole.toString()));
        Map<String,Set<String>> observed = new LinkedHashMap<>();
        Map<String,Object> page = object(get(first, "/api/v1/admin/users").body());
        for (Object value : (List<?>) page.get("items")) {
            @SuppressWarnings("unchecked") Map<String,Object> user = (Map<String,Object>) value;
            observed.put(user.get("username").toString(), Set.copyOf(((List<?>) user.get("roleIds")).stream().map(Object::toString).toList()));
            assertEquals(false, user.get("mustChangePassword"));
        }
        assertEquals(expected, observed);
        assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM app_user", Integer.class));
        assertEquals(2, managers());
        checks.add(Map.of("name", "administration-exact-fixture-roster-and-assignments", "state", "PASS", "userCount", 3, "activeManagerCount", 2, "combinedRolesSupported", true, "unapprovedExtraUsers", 0, "grantChangeRevokedSessionStatus", 401));

        status(send(first, "POST", "/api/v1/auth/logout", Map.of(), null), 204); status(get(first, "/api/v1/auth/me"), 401);
        status(loginResponse(client(), firstName, secret()), 401);
        var reset = send(second, "POST", "/api/v1/admin/users/" + firstId + "/reset-password", Map.of(), null); status(reset, 200);
        String recoverySecret = object(reset.body()).get("temporaryPassword").toString();
        status(loginResponse(client(), firstName, firstSecret), 401);
        HttpClient resetInitial = login(firstName, recoverySecret); status(get(resetInitial, "/api/v1/admin/users"), 403);
        String recoveredSecret = secret(); complete(resetInitial, recoverySecret, recoveredSecret);
        HttpClient recovered = login(firstName, recoveredSecret); usable(recovered); usable(second);
        checks.add(Map.of("name", "another-usable-manager-recovers-lost-credential", "state", "PASS", "lostCredentialStatus", 401, "resetByOtherManagerStatus", 200, "oldCredentialStatus", 401, "firstUseAdminStatus", 403, "recoveredAdminStatus", 200));

        version = jdbc.queryForObject("SELECT version FROM app_user WHERE id=?", Long.class, secondId);
        status(send(recovered, "PATCH", "/api/v1/admin/users/" + secondId, Map.of("active", false), version), 200);
        status(get(second, "/api/v1/auth/me"), 401); assertEquals(1, managers());
        long firstVersion = jdbc.queryForObject("SELECT version FROM app_user WHERE id=?", Long.class, firstId);
        error(send(recovered, "PATCH", "/api/v1/admin/users/" + firstId, Map.of("active", false), firstVersion), 409, "LAST_MANAGER_REQUIRED");
        error(send(recovered, "POST", "/api/v1/admin/users/" + firstId + "/reset-password", Map.of(), null), 409, "SELF_RESET_BLOCKED");
        checks.add(Map.of("name", "last-active-manager-and-self-reset-guards", "state", "PASS", "disabledManagerSessionStatus", 401, "lastManagerDeactivationStatus", 409, "selfResetStatus", 409));

        status(send(recovered, "POST", "/api/v1/auth/logout", Map.of(), null), 204);
        for (HttpClient old : List.of(initial, first, secondInitial, second, resetInitial, recovered)) status(get(old, "/api/v1/auth/me"), 401);
        String beforeLossFingerprint = identityFingerprint();
        status(loginResponse(client(), firstName, secret()), 401); // forgotten credential, no retained admin session
        status(loginResponse(client(), secondName, secondSecret), 401); // spare manager inactive
        HttpClient anonymous = client(); status(get(anonymous, "/api/v1/admin/users"), 401);
        status(send(anonymous, "POST", "/api/v1/admin/users/" + firstId + "/reset-password", Map.of(), null), 401);
        status(send(anonymous, "PATCH", "/api/v1/admin/users/" + secondId, Map.of("active", true), null), 401);
        assertThrows(IllegalStateException.class, () -> bootstrap.bootstrap("qualification_replacement_" + run.substring(0,8), "تهيئة مرفوضة", secret().toCharArray()));
        assertEquals(beforeLossFingerprint, identityFingerprint());
        assertEquals(firstId, jdbc.queryForObject("SELECT manager_user_id FROM manager_bootstrap WHERE singleton_id=1", UUID.class));
        checks.add(Map.of("name", "loss-of-last-accessible-administrator", "state", "PASS", "unknownCredentialStatus", 401, "inactiveSpareLoginStatus", 401, "anonymousAdminStatus", 401, "anonymousResetStatus", 401, "anonymousReactivationStatus", 401, "repeatBootstrapRejected", true, "identityRowsUnchanged", true));

        Map<String,Object> evidence = new LinkedHashMap<>();
        evidence.put("instruction", 18); evidence.put("name", "isolated-account-administration-and-loss"); evidence.put("state", "PASS");
        evidence.put("runId", run); evidence.put("syntheticFixtureOnly", true); evidence.put("productionProvisioning", "NOT RUN");
        evidence.put("identityWrites", "CURRENT_BOOTSTRAP_INITIALIZER_AND_ADMINISTRATION_HTTPS_API_ONLY");
        evidence.put("fixedDevelopmentNamesOrPasswordsUsed", false); evidence.put("identitySqlWritesUsed", false);
        evidence.put("scenarioChecks", checks); evidence.put("finalIdentityFingerprint", beforeLossFingerprint);
        evidence.put("lastAdministratorRecovery", "BLOCKED_WITHOUT_ANOTHER_USABLE_MANAGER_OR_SEPARATELY_AUTHORIZED_HOST_RECOVERY");
        evidence.put("credentialExpiryF03", "OPEN; instruction 17 regression remains FAIL");
        Files.writeString(root.resolve("api-evidence.json"), json.writeValueAsString(evidence));
    }

    private String secret() { return "Aa1" + UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", ""); }
    private UUID role(String code) { return jdbc.queryForObject("SELECT id FROM app_role WHERE code=?", UUID.class, code); }
    private int managers() { return jdbc.queryForObject("SELECT count(*) FROM app_user u JOIN user_role ur ON ur.user_id=u.id JOIN app_role r ON r.id=ur.role_id WHERE u.active AND r.code='SYSTEM_MANAGER' AND r.protected", Integer.class); }
    private String identityFingerprint() throws Exception {
        String canonical = jdbc.queryForObject("SELECT jsonb_build_object('users',(SELECT jsonb_agg(to_jsonb(u) ORDER BY id) FROM app_user u),'assignments',(SELECT jsonb_agg(to_jsonb(ur) ORDER BY id) FROM user_role ur),'bootstrap',(SELECT jsonb_agg(to_jsonb(b) ORDER BY singleton_id) FROM manager_bootstrap b))::text", String.class);
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
    private Map<String,Object> create(HttpClient admin, String username, String display, List<UUID> roles) throws Exception {
        var response = send(admin, "POST", "/api/v1/admin/users", Map.of("username", username, "displayName", display, "roleIds", roles), null); status(response, 201); return object(response.body());
    }
    @SuppressWarnings("unchecked") private UUID id(Map<String,Object> created) { return UUID.fromString(((Map<String,Object>) created.get("user")).get("id").toString()); }
    private void complete(HttpClient initial, String old, String replacement) throws Exception { status(send(initial, "POST", "/api/v1/auth/change-password", Map.of("currentPassword", old, "newPassword", replacement), null), 204); }
    private void usable(HttpClient client) throws Exception { status(get(client, "/api/v1/admin/users"), 200); status(get(client, "/api/v1/admin/roles"), 200); var me = object(get(client, "/api/v1/auth/me").body()); assertEquals(true, me.get("protectedManager")); assertEquals(false, me.get("mustChangePassword")); }
    private HttpClient client() throws Exception {
        KeyStore trust = KeyStore.getInstance("PKCS12"); try (var stream = Files.newInputStream(root.resolve("loopback.p12"))) { trust.load(stream, TLS_PASSWORD.toCharArray()); }
        var factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); factory.init(trust);
        SSLContext tls = SSLContext.getInstance("TLS"); tls.init(null, factory.getTrustManagers(), null);
        return HttpClient.newBuilder().sslContext(tls).cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(10)).build();
    }
    private HttpClient login(String username, String password) throws Exception { HttpClient client = client(); status(loginResponse(client, username, password), 200); return client; }
    private HttpResponse<byte[]> loginResponse(HttpClient client, String username, String password) throws Exception { return send(client, "POST", "/api/v1/auth/login", Map.of("username", username, "password", password), null); }
    private HttpResponse<byte[]> send(HttpClient client, String method, String path, Map<String,?> body, Long version) throws Exception {
        var csrf = get(client, "/api/v1/auth/csrf"); status(csrf, 200); var token = object(csrf.body()); String base = "https://127.0.0.1:" + port;
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(30)).header(token.get("headerName").toString(), token.get("token").toString()).header("Origin", base).header("Content-Type", "application/json");
        if (version != null) request.header("If-Match", "\"" + version + "\"");
        return client.send(request.method(method, HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build(), HttpResponse.BodyHandlers.ofByteArray());
    }
    private HttpResponse<byte[]> get(HttpClient client, String path) throws Exception { return client.send(HttpRequest.newBuilder(URI.create("https://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofByteArray()); }
    @SuppressWarnings("unchecked") private Map<String,Object> object(byte[] bytes) { return json.readValue(bytes, Map.class); }
    private void status(HttpResponse<byte[]> response, int expected) { assertEquals(expected, response.statusCode(), () -> new String(response.body(), java.nio.charset.StandardCharsets.UTF_8)); }
    private void error(HttpResponse<byte[]> response, int expected, String code) { status(response, expected); assertEquals(code, object(response.body()).get("code")); }
}

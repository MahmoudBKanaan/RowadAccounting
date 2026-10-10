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
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

/** Real HTTPS and PostgreSQL, never MockMvc. Expiry regressions deliberately stay
 * red if the executable baseline counts an expired manager as usable. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_MANAGER_VERIFY_RUN_ID", matches = "[a-f0-9]{32}")
class ProtectedManagerSafeguardsApiTests {
    private static final String PASSWORD = "Manager-Verify-2026!";
    private static final String TLS_PASSWORD = "Manager-TLS-Test-2026!";
    private static Path evidenceRoot;
    private static Path keyStore;
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordService passwords;
    @Autowired ObjectMapper json;
    private UUID a, b, outsider, managerRole, employeeRole, delegatedRole;
    private String prefix;
    private List<String> originalGrants;
    private long originalRoleVersion;
    private String originalName, originalDescription;

    @DynamicPropertySource static void isolatedInputs(DynamicPropertyRegistry properties) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        Path cluster = Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath();
        assertTrue(cluster.getParent().getFileName().toString().equals("cluster")
                || cluster.getFileName().toString().equals("cluster"));
        evidenceRoot = Path.of(System.getenv("ROWAD_MANAGER_VERIFY_ROOT")).toRealPath();
        assertEquals(evidenceRoot.resolve("cluster"), cluster);
        assertEquals(Path.of("C:/RowadBuildCache/disposable/manager-safeguards").toRealPath(), evidenceRoot.getParent());
        assertEquals(System.getenv("ROWAD_MANAGER_VERIFY_RUN_ID"), Files.readString(evidenceRoot.resolve("ROWAD_MANAGER_VERIFY.marker")).trim());
        keyStore = evidenceRoot.resolve("loopback.p12").toRealPath();
        properties.add("server.ssl.enabled", () -> true);
        properties.add("server.ssl.key-store", () -> keyStore.toUri().toString());
        properties.add("server.ssl.key-store-type", () -> "PKCS12");
        properties.add("server.ssl.key-store-password", () -> TLS_PASSWORD);
        properties.add("spring.datasource.hikari.maximum-pool-size", () -> 8);
    }

    @BeforeEach void seed() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM app_user", Integer.class));
        managerRole = role("SYSTEM_MANAGER"); employeeRole = role("EMPLOYEE");
        originalGrants = grants();
        originalRoleVersion = jdbc.queryForObject("SELECT version FROM app_role WHERE id=?", Long.class, managerRole);
        originalName = jdbc.queryForObject("SELECT name_ar FROM app_role WHERE id=?", String.class, managerRole);
        originalDescription = jdbc.queryForObject("SELECT description_ar FROM app_role WHERE id=?", String.class, managerRole);
        prefix = "manager17_" + UUID.randomUUID().toString().replace("-", "");
        a = user("a", managerRole); b = user("b", managerRole);
        delegatedRole = UUID.randomUUID();
        jdbc.update("INSERT INTO app_role(id,code,name_ar,protected) VALUES (?,?,'صلاحيات مفوضة',false)", delegatedRole, "DELEGATED_" + prefix.substring(10).toUpperCase());
        for (String grant : List.of("users.manage", "roles.manage")) jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) VALUES (?,?,?)", UUID.randomUUID(), delegatedRole, grant);
        outsider = user("outsider", delegatedRole);
    }

    @AfterEach void cleanupOwnedFixture() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        // The runner starts an empty, marked cluster and verifies zero users before
        // each test. Test-only cleanup is not an application recovery operation.
        jdbc.update("DELETE FROM idempotency_record");
        jdbc.update("DELETE FROM spring_session");
        jdbc.update("DELETE FROM user_role");
        jdbc.update("DELETE FROM app_user");
        if (delegatedRole != null) jdbc.update("DELETE FROM app_role WHERE id=?", delegatedRole);
        if (originalGrants != null) {
            jdbc.update("DELETE FROM role_permission WHERE role_id=?", managerRole);
            for (String grant : originalGrants) jdbc.update("INSERT INTO role_permission(id,role_id,permission_key) VALUES (?,?,?)", UUID.randomUUID(), managerRole, grant);
            jdbc.update("UPDATE app_role SET name_ar=?,description_ar=?,version=? WHERE id=?", originalName, originalDescription, originalRoleVersion, managerRole);
        }
    }

    @Test void twoValidManagersCanIndependentlyAdministerWithoutAMembershipMaximum() throws Exception {
        HttpClient first = login("a", PASSWORD), second = login("b", PASSWORD);
        assertEquals(2, activeManagers()); assertUsable(first); assertUsable(second);
        assertStatus(send(first, "PATCH", "/api/v1/admin/users/" + outsider,
                Map.of("displayName", "تعديل المدير الأول"), version(outsider)), 200);
        assertStatus(send(second, "PATCH", "/api/v1/admin/users/" + outsider,
                Map.of("displayName", "تعديل المدير الثاني"), version(outsider)), 200);
        assertEquals("تعديل المدير الثاني", jdbc.queryForObject(
                "SELECT display_name FROM app_user WHERE id=?", String.class, outsider));
        assertEquals(2, activeManagers()); assertEquals(originalGrants, grants());
        // Fresh independent logins after both real administration writes prove
        // usability, beyond merely counting active protected-role assignments.
        assertUsable(login("a", PASSWORD)); assertUsable(login("b", PASSWORD));
        evidence("two-valid-managers", Map.of("validManagersBefore", 2,
                "validManagersAfter", 2, "independentAdministrativeWriteStatuses", List.of(200, 200),
                "freshIndependentLoginAndAdminStatus", 200, "protectedCoreGrantsPreserved", true,
                "membershipMaximumRequired", false), "PASS");
    }

    @Test void multipleManagersCanBeCreatedAndAssignedThroughApi() throws Exception {
        HttpClient admin = login("a", PASSWORD);
        var created = send(admin, "POST", "/api/v1/admin/users", Map.of("username", prefix + "c", "displayName", "مدير إضافي", "roleIds", List.of(managerRole)), null);
        assertStatus(created, 201);
        Map<String,Object> result = object(created.body());
        @SuppressWarnings("unchecked") Map<String,Object> user = (Map<String,Object>) result.get("user");
        UUID c = UUID.fromString(user.get("id").toString());
        HttpClient temporary = login("c", result.get("temporaryPassword").toString());
        assertStatus(get(temporary, "/api/v1/admin/users"), 403);
        assertStatus(send(temporary, "POST", "/api/v1/auth/change-password", Map.of("currentPassword", result.get("temporaryPassword"), "newPassword", PASSWORD), null), 204);
        assertUsable(login("c", PASSWORD));
        assertEquals(3, activeManagers());
        HttpClient previousOutsider = login("outsider", PASSWORD);
        assertStatus(send(admin, "PATCH", "/api/v1/admin/users/" + outsider, Map.of("roleIds", List.of(managerRole)), version(outsider)), 200);
        assertStatus(get(previousOutsider, "/api/v1/auth/me"), 401);
        assertUsable(login("outsider", PASSWORD));
        assertEquals(4, activeManagers());
        assertStatus(send(admin, "PATCH", "/api/v1/admin/users/" + c, Map.of("roleIds", List.of(employeeRole)), version(c)), 200);
        assertStatus(send(admin, "PATCH", "/api/v1/admin/users/" + b, Map.of("active", false), version(b)), 200);
        assertEquals(2, activeManagers()); assertUsable(admin);
        evidence("multiple-managers", Map.of("maximumObservedActiveManagers", 4, "finalActiveManagers", 2, "creationStatus", 201, "assignmentStatus", 200, "temporaryPasswordCompletionStatus", 204), "PASS");
    }

    @Test void protectedRoleAndBothCoreGrantsSurviveRejectedApiEdits() throws Exception {
        HttpClient admin = login("a", PASSWORD);
        String endpoint = "/api/v1/admin/roles/" + managerRole;
        assertError(send(admin, "DELETE", endpoint, Map.of(), originalRoleVersion), 409, "PROTECTED_ROLE");
        for (String core : List.of("users.manage", "roles.manage")) {
            assertError(send(admin, "PUT", endpoint, roleBody(originalGrants.stream().filter(g -> !g.equals(core)).toList()), originalRoleVersion), 409, "LAST_MANAGER_REQUIRED");
            assertEquals(originalGrants, grants()); assertUsable(admin);
        }
        List<String> reduced = originalGrants.stream().filter(g -> !g.equals("catalog.manage")).toList();
        HttpClient second = login("b", PASSWORD);
        assertStatus(send(admin, "PUT", endpoint, roleBody(reduced), originalRoleVersion), 200);
        assertStatus(get(admin, "/api/v1/auth/me"), 401); assertStatus(get(second, "/api/v1/auth/me"), 401);
        assertUsable(login("a", PASSWORD)); assertUsable(login("b", PASSWORD));
        assertTrue(jdbc.queryForObject("SELECT protected FROM app_role WHERE id=? AND code='SYSTEM_MANAGER'", Boolean.class, managerRole));
        evidence("protected-role-and-core-grants", Map.of("protectedDeletionStatus", 409, "missingUsersManageStatus", 409, "missingRolesManageStatus", 409, "permittedNonCoreEditStatus", 200, "revokedSessions", 2, "activeManagers", activeManagers()), "PASS");
    }

    @Test void lastActiveManagerCannotBeDeactivatedDeletedOrUnassigned() throws Exception {
        HttpClient admin = login("a", PASSWORD);
        assertStatus(send(admin, "PATCH", "/api/v1/admin/users/" + b, Map.of("active", false), version(b)), 200);
        long beforeVersion = version(a);
        String endpoint = "/api/v1/admin/users/" + a;
        assertError(send(admin, "PATCH", endpoint, Map.of("active", false), beforeVersion), 409, "LAST_MANAGER_REQUIRED");
        assertError(send(admin, "DELETE", endpoint, Map.of(), beforeVersion), 409, "LAST_MANAGER_REQUIRED");
        assertError(send(admin, "PATCH", endpoint, Map.of("roleIds", List.of(employeeRole)), beforeVersion), 409, "LAST_MANAGER_REQUIRED");
        assertError(send(admin, "PATCH", endpoint, Map.of("active", false, "roleIds", List.of(employeeRole)), beforeVersion), 409, "LAST_MANAGER_REQUIRED");
        assertEquals(beforeVersion, version(a)); assertEquals(1, activeManagers()); assertUsable(admin);
        evidence("last-active-manager", Map.of("rejectedChanges", 4, "inactiveManagerCounted", false, "survivingActiveManagers", 1, "survivingManagerApiStatus", 200), "PASS");
    }

    @Test void delegatedAdminGrantsDoNotConferProtectedManagerMembership() throws Exception {
        HttpClient other = login("outsider", PASSWORD);
        Map<String,Object> me = object(get(other, "/api/v1/auth/me").body());
        assertEquals(false, me.get("protectedManager"));
        assertTrue(((List<?>) me.get("permissions")).containsAll(List.of("users.manage", "roles.manage")));
        for (String endpoint : List.of("/api/v1/admin/users", "/api/v1/admin/roles", "/api/v1/admin/permissions")) assertStatus(get(other, endpoint), 403);
        assertStatus(send(other, "PATCH", "/api/v1/admin/users/" + a, Map.of("active", false), version(a)), 403);
        assertStatus(send(other, "DELETE", "/api/v1/admin/users/" + a, Map.of(), version(a)), 403);
        assertStatus(send(other, "POST", "/api/v1/admin/users/" + a + "/reset-password", Map.of(), null), 403);
        assertStatus(send(other, "PUT", "/api/v1/admin/roles/" + managerRole, roleBody(originalGrants), originalRoleVersion), 403);
        assertStatus(send(other, "DELETE", "/api/v1/admin/roles/" + managerRole, Map.of(), originalRoleVersion), 403);
        assertStatus(get(client(), "/api/v1/admin/users"), 401);
        assertEquals(2, activeManagers()); assertEquals(originalGrants, grants());
        evidence("grant-alone-denied", Map.of("authenticatedForbiddenRequests", 8, "anonymousStatus", 401, "activeManagersUnchanged", 2), "PASS");
    }

    @Test void staleAdministrativeVersionsCannotBypassSafety() throws Exception {
        HttpClient admin = login("a", PASSWORD);
        assertError(send(admin, "PATCH", "/api/v1/admin/users/" + b, Map.of("active", false), version(b) + 1), 409, "STALE_VERSION");
        assertError(send(admin, "DELETE", "/api/v1/admin/users/" + b, Map.of(), version(b) + 1), 409, "STALE_VERSION");
        assertError(send(admin, "PUT", "/api/v1/admin/roles/" + managerRole, roleBody(originalGrants), originalRoleVersion + 1), 409, "STALE_VERSION");
        assertEquals(2, activeManagers()); assertEquals(originalGrants, grants());
        evidence("stale-version", Map.of("staleRequestsRejected", 3, "activeManagersUnchanged", 2), "PASS");
    }

    @Test void selfResetIsBlockedAndOtherManagerCanCompleteReset() throws Exception {
        HttpClient admin = login("a", PASSWORD), second = login("b", PASSWORD);
        assertError(send(admin, "POST", "/api/v1/admin/users/" + a + "/reset-password", Map.of(), null), 409, "SELF_RESET_BLOCKED");
        var reset = send(admin, "POST", "/api/v1/admin/users/" + b + "/reset-password", Map.of(), null); assertStatus(reset, 200);
        assertStatus(get(second, "/api/v1/auth/me"), 401);
        String temporary = object(reset.body()).get("temporaryPassword").toString();
        HttpClient initial = login("b", temporary);
        assertStatus(get(initial, "/api/v1/admin/users"), 403);
        assertStatus(send(initial, "POST", "/api/v1/auth/change-password", Map.of("currentPassword", temporary, "newPassword", PASSWORD), null), 204);
        assertUsable(login("b", PASSWORD)); assertUsable(admin);
        evidence("credential-reset", Map.of("selfResetStatus", 409, "otherResetStatus", 200, "oldSessionStatus", 401, "firstUseAdminStatus", 403, "passwordChangeStatus", 204), "PASS");
    }

    @RepeatedTest(3) void concurrentDeactivationsKeepOneUsableManager() throws Exception { race("deactivate-deactivate"); }
    @RepeatedTest(3) void concurrentUnassignmentAndDeactivationKeepOneUsableManager() throws Exception { race("unassign-deactivate"); }
    @RepeatedTest(3) void concurrentCoreGrantRemovalAndDeactivationKeepOneUsableManager() throws Exception { race("core-grant-deactivate"); }

    private void race(String kind) throws Exception {
        HttpClient first = login("a", PASSWORD), second = login("a", PASSWORD);
        HttpRequest commandA = switch (kind) {
            case "unassign-deactivate" -> request(first, "PATCH", "/api/v1/admin/users/" + a, Map.of("roleIds", List.of(employeeRole)), version(a));
            case "core-grant-deactivate" -> request(first, "PUT", "/api/v1/admin/roles/" + managerRole, roleBody(originalGrants.stream().filter(g -> !g.equals("roles.manage")).toList()), originalRoleVersion);
            default -> request(first, "PATCH", "/api/v1/admin/users/" + a, Map.of("active", false), version(a));
        };
        HttpRequest commandB = request(second, "PATCH", "/api/v1/admin/users/" + b, Map.of("active", false), version(b));
        List<Map<String,Object>> waiters = new ArrayList<>();
        HttpResponse<byte[]> ra, rb;
        int blockerPid;
        try (Connection blocker = observer(); Connection monitor = observer(); var pool = Executors.newFixedThreadPool(2)) {
            blocker.setAutoCommit(false);
            try (var sql = blocker.createStatement(); var row = sql.executeQuery("SELECT pg_backend_pid()")) { assertTrue(row.next()); blockerPid = row.getInt(1); }
            try (var sql = blocker.prepareStatement("SELECT id FROM app_role WHERE id=? FOR UPDATE")) { sql.setObject(1, managerRole); try (var row = sql.executeQuery()) { assertTrue(row.next()); } }
            var fa = pool.submit(() -> first.send(commandA, HttpResponse.BodyHandlers.ofByteArray()));
            var fb = pool.submit(() -> second.send(commandB, HttpResponse.BodyHandlers.ofByteArray()));
            try {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                do {
                    waiters.clear();
                    try (var sql = monitor.createStatement(); var rows = sql.executeQuery("SELECT pid,wait_event,pg_blocking_pids(pid)::text FROM pg_stat_activity WHERE datname=current_database() AND usename='rowad_runtime' AND state='active' AND wait_event_type='Lock' AND position('SYSTEM_MANAGER' in query)>0 AND position('FOR UPDATE' in query)>0")) {
                        while (rows.next()) waiters.add(Map.of("pid", rows.getInt(1), "waitEvent", rows.getString(2), "blockingPids", rows.getString(3)));
                    }
                    if (waiters.size() == 2) break;
                    Thread.sleep(100);
                } while (System.nanoTime() < deadline);
                assertEquals(2, waiters.size(), "Both API commands must demonstrably wait on the database manager lock");
                assertEquals(2, waiters.stream().map(w -> w.get("pid")).distinct().count());
                assertTrue(waiters.stream().allMatch(w -> !"{}".equals(w.get("blockingPids"))));
                assertTrue(waiters.stream().anyMatch(w -> w.get("blockingPids").toString().contains(Integer.toString(blockerPid))));
            } finally { blocker.commit(); }
            ra = fa.get(30, TimeUnit.SECONDS); rb = fb.get(30, TimeUnit.SECONDS);
        }
        assertEquals(1, List.of(ra, rb).stream().filter(r -> r.statusCode() == 200).count(), statusText(ra) + "; " + statusText(rb));
        var denied = ra.statusCode() == 200 ? rb : ra;
        if (denied.statusCode() == 409) assertError(denied, 409, "LAST_MANAGER_REQUIRED"); else assertStatus(denied, 401);
        assertEquals(1, activeManagers());
        assertTrue(grants().containsAll(List.of("users.manage", "roles.manage")));
        String survivor = jdbc.queryForObject("SELECT username FROM app_user u JOIN user_role ur ON ur.user_id=u.id WHERE u.active=true AND ur.role_id=?", String.class, managerRole).substring(prefix.length());
        assertUsable(login(survivor, PASSWORD));
        evidence("race-" + kind, Map.of("blockerPid", blockerPid, "blockedRuntimeConnections", waiters, "firstStatus", ra.statusCode(), "secondStatus", rb.statusCode(), "denialCode", object(denied.body()).get("code"), "survivingActiveManagers", 1, "survivingManagerLoginAndAdminStatus", 200), "PASS");
    }

    @ParameterizedTest @ValueSource(strings = {"deactivate", "unassign", "delete"})
    void expiredOtherManagerCannotDisplaceLastLoginUsableManager(String command) throws Exception {
        HttpClient admin = login("a", PASSWORD);
        var reset = send(admin, "POST", "/api/v1/admin/users/" + b + "/reset-password", Map.of(), null); assertStatus(reset, 200);
        String temporary = object(reset.body()).get("temporaryPassword").toString();
        // Advance only the fixture's expiry, avoiding a one-hour wait. Membership,
        // active flag and hash are the actual protected reset endpoint's result.
        jdbc.update("UPDATE app_user SET temporary_credential_expires_at=clock_timestamp()-interval '1 second' WHERE id=?", b);
        assertStatus(loginResponse(client(), "b", temporary), 401);
        long before = activeManagers(); assertEquals(2, before);
        var removal = send(admin, command.equals("delete") ? "DELETE" : "PATCH", "/api/v1/admin/users/" + a,
                command.equals("deactivate") ? Map.of("active", false) : command.equals("unassign") ? Map.of("roleIds", List.of(employeeRole)) : Map.of(), version(a));
        long usable = jdbc.queryForObject("SELECT count(*) FROM app_user u JOIN user_role ur ON ur.user_id=u.id WHERE ur.role_id=? AND u.active=true AND (NOT u.must_change_password OR u.temporary_credential_expires_at IS NULL OR u.temporary_credential_expires_at>clock_timestamp())", Long.class, managerRole);
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("command", command); result.put("expiredManagerLoginStatus", 401); result.put("activeManagerAssignmentsBefore", before);
        result.put("expectedRemovalStatus", 409); result.put("actualRemovalStatus", removal.statusCode()); result.put("activeManagerAssignmentsAfter", activeManagers());
        result.put("loginEligibleManagersAfter", usable); result.put("requiredCoreGrantsStillPresent", grants().containsAll(List.of("users.manage", "roles.manage")));
        evidence("expiry-gap-" + command, result, removal.statusCode() == 409 && usable >= 1 ? "PASS" : "FAIL");
        assertError(removal, 409, "LAST_MANAGER_REQUIRED");
        assertTrue(usable >= 1, "An active assignment with an expired credential is not a usable manager");
    }

    private UUID role(String code) { return jdbc.queryForObject("SELECT id FROM app_role WHERE code=?", UUID.class, code); }
    private UUID user(String suffix, UUID role) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES (?,?,?,'اختبار المدير',?,false)", id, prefix + suffix, prefix + suffix, passwords.hash(PASSWORD.toCharArray()));
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)", UUID.randomUUID(), id, role); return id;
    }
    private long version(UUID id) { return jdbc.queryForObject("SELECT version FROM app_user WHERE id=?", Long.class, id); }
    private int activeManagers() { return jdbc.queryForObject("SELECT count(*) FROM app_user u JOIN user_role ur ON ur.user_id=u.id WHERE u.active=true AND ur.role_id=?", Integer.class, managerRole); }
    private List<String> grants() { return jdbc.query("SELECT permission_key FROM role_permission WHERE role_id=? ORDER BY permission_key", (r,i) -> r.getString(1), managerRole); }
    private Map<String,Object> roleBody(List<String> grants) { return Map.of("nameAr", originalName, "descriptionAr", originalDescription, "permissionKeys", grants); }
    private Connection observer() throws Exception { return DriverManager.getConnection(System.getenv("ROWAD_DB_URL"), "postgres", "disposable-trust-only"); }
    private void evidence(String name, Map<String,Object> facts, String state) throws Exception {
        Map<String,Object> record = new LinkedHashMap<>(facts); record.put("state", state); record.put("name", name); record.put("runId", System.getenv("ROWAD_MANAGER_VERIFY_RUN_ID"));
        Files.writeString(evidenceRoot.resolve(name + "-" + UUID.randomUUID() + ".json"), json.writeValueAsString(record));
    }
    private void assertUsable(HttpClient client) throws Exception {
        assertStatus(get(client, "/api/v1/admin/users"), 200); assertStatus(get(client, "/api/v1/admin/roles"), 200);
        Map<String,Object> me = object(get(client, "/api/v1/auth/me").body());
        assertEquals(true, me.get("protectedManager")); assertEquals(false, me.get("mustChangePassword"));
        assertTrue(((List<?>) me.get("permissions")).containsAll(List.of("users.manage", "roles.manage")));
    }
    private HttpClient client() throws Exception {
        KeyStore trust = KeyStore.getInstance("PKCS12");
        try (var stream = Files.newInputStream(keyStore)) { trust.load(stream, TLS_PASSWORD.toCharArray()); }
        var factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); factory.init(trust);
        SSLContext tls = SSLContext.getInstance("TLS"); tls.init(null, factory.getTrustManagers(), null);
        return HttpClient.newBuilder().sslContext(tls).cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(10)).build();
    }
    private HttpClient login(String suffix, String password) throws Exception { HttpClient client = client(); assertStatus(loginResponse(client, suffix, password), 200); return client; }
    private HttpResponse<byte[]> loginResponse(HttpClient client, String suffix, String password) throws Exception { return send(client, "POST", "/api/v1/auth/login", Map.of("username", prefix + suffix, "password", password), null); }
    private HttpResponse<byte[]> send(HttpClient client, String method, String path, Map<String,?> body, Long version) throws Exception { return client.send(request(client, method, path, body, version), HttpResponse.BodyHandlers.ofByteArray()); }
    private HttpRequest request(HttpClient client, String method, String path, Map<String,?> body, Long version) throws Exception {
        var csrf = get(client, "/api/v1/auth/csrf"); assertStatus(csrf, 200); Map<String,Object> token = object(csrf.body());
        String base = "https://127.0.0.1:" + port;
        var builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(45)).header(token.get("headerName").toString(), token.get("token").toString())
                .header("Origin", base).header("Idempotency-Key", UUID.randomUUID().toString()).header("Content-Type", "application/json");
        if (version != null) builder.header("If-Match", "\"" + version + "\"");
        return builder.method(method, HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
    }
    private HttpResponse<byte[]> get(HttpClient client, String path) throws Exception { return client.send(HttpRequest.newBuilder(URI.create("https://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofByteArray()); }
    @SuppressWarnings("unchecked") private Map<String,Object> object(byte[] bytes) { return json.readValue(bytes, Map.class); }
    private String statusText(HttpResponse<byte[]> r) { return r.statusCode() + " " + new String(r.body(), java.nio.charset.StandardCharsets.UTF_8); }
    private void assertStatus(HttpResponse<byte[]> r, int expected) { assertEquals(expected, r.statusCode(), () -> statusText(r)); }
    private void assertError(HttpResponse<byte[]> r, int expected, String code) { assertStatus(r, expected); assertEquals(code, object(r.body()).get("code")); }
}

package com.rowad;

import com.rowad.notifications.EventDispatcher;
import com.rowad.identity.AuthenticationService;
import com.rowad.identity.PasswordService;
import com.rowad.reporting.ReportPeriodResolver;
import com.rowad.reporting.ReportReadService;
import com.rowad.reporting.ReportType;
import com.rowad.reporting.ReportDatasetExpiry;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.operations.LocalMaintenanceControl;
import com.rowad.operations.LocalWorkRegistry;
import com.rowad.operations.MaintenancePhase;
import com.rowad.operations.MaintenanceService;
import com.rowad.shared.commands.CommandOperation;
import com.rowad.shared.commands.IdempotencyService;
import com.rowad.testing.DisposableDatabaseGuard;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class MaintenanceBarrierIntegrationTests {
    private static final String LOCAL_SECRET = "disposable-test-only-local-maintenance-secret-2026";

    @DynamicPropertySource
    static void refuseNonDisposableDatabaseBeforeContextStarts(DynamicPropertyRegistry registry) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        registry.add("ROWAD_MAINTENANCE_CONTROL_TOKEN", () -> LOCAL_SECRET);
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    @Autowired private BusinessMutationInterceptor barrier;
    @Autowired private LocalWorkRegistry localWork;
    @Autowired private MaintenanceService maintenance;
    @Autowired private LocalMaintenanceControl control;
    @Autowired private ObjectMapper mapper;
    @Autowired private IdempotencyService commands;
    @Autowired private EventDispatcher dispatcher;
    @Autowired private AuthenticationService authentication;
    @Autowired private PasswordService passwords;
    @Autowired private ReportReadService reports;
    @Autowired private ReportPeriodResolver periods;
    @Autowired private ReportDatasetExpiry reportExpiry;
    @LocalServerPort private int port;
    @LocalManagementPort private int managementPort;

    @AfterEach
    void restoreDisposableControlState() {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        if (maintenance.status().blocked()) {
            if (maintenance.status().phase() == MaintenancePhase.RECOVERY) {
                // This is a marked disposable DB only; production RECOVERY is
                // released exclusively by the guarded host cutover procedure.
                jdbc.update("UPDATE maintenance_state SET phase='IDLE', "
                        + "business_writes_blocked=false, lease_token=NULL, owner_id=NULL, "
                        + "heartbeat_at=NULL, lease_expires_at=NULL, "
                        + "updated_at=clock_timestamp(), version=version+1 "
                        + "WHERE singleton_id=1 AND phase='RECOVERY'");
            } else {
                maintenance.controlledRecovery(true, "TEST_FIXTURE_CLEANUP");
            }
        }
    }

    @Test
    void capturedRecoveryLeaseCannotBeUnlockedByGenericReaderRecovery() {
        UUID oldToken = maintenance.prepare("old-backup-reader");
        jdbc.update("UPDATE maintenance_state SET phase='RECOVERY', "
                + "lease_expires_at=clock_timestamp()+interval '5 minutes', "
                + "heartbeat_at=clock_timestamp() "
                + "WHERE singleton_id=1 AND lease_token=?", oldToken);
        assertThrows(BusinessRuleException.class, () -> maintenance.release(oldToken, true));
        jdbc.update("UPDATE maintenance_state SET "
                + "lease_expires_at=clock_timestamp()-interval '1 second', "
                + "heartbeat_at=clock_timestamp()-interval '10 minutes' "
                + "WHERE singleton_id=1 AND lease_token=?", oldToken);
        assertThrows(BusinessRuleException.class,
                () -> maintenance.controlledRecovery(true, "OLD_READER_STOPPED"));
        assertEquals(MaintenancePhase.RECOVERY, maintenance.status().phase());
        assertTrue(maintenance.status().blocked());
        assertThrows(BusinessRuleException.class,
                () -> new TransactionTemplate(manager).execute(status -> {
                    barrier.admit();
                    return null;
                }));
    }

    @Test
    void prepareDrainsDbTransactionsQuiesceDrainsLocalWorkAndStaleLeaseStaysClosed()
            throws Exception {
        assertEquals(MaintenancePhase.IDLE, maintenance.status().phase());
        LocalWorkRegistry.Ticket ticket = localWork.tryEnter();
        assertNotNull(ticket);
        CountDownLatch admitted = new CountDownLatch(1);
        CountDownLatch releaseTransaction = new CountDownLatch(1);
        CountDownLatch preparing = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(3);
        try {
            var write = pool.submit(() -> new TransactionTemplate(manager).execute(status -> {
                barrier.admit();
                admitted.countDown();
                try { assertTrue(releaseTransaction.await(10, TimeUnit.SECONDS)); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
                return true;
            }));
            assertTrue(admitted.await(10, TimeUnit.SECONDS));
            var prepare = pool.submit(() -> {
                preparing.countDown();
                return maintenance.prepare("test-backup-host");
            });
            assertTrue(preparing.await(10, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> prepare.get(250, TimeUnit.MILLISECONDS));
            releaseTransaction.countDown();
            assertTrue(write.get(10, TimeUnit.SECONDS));
            UUID token = prepare.get(10, TimeUnit.SECONDS);
            assertEquals(MaintenancePhase.PREPARING, maintenance.status().phase());

            BusinessRuleException denied = assertThrows(BusinessRuleException.class,
                    () -> new TransactionTemplate(manager).execute(status -> { barrier.admit(); return null; }));
            assertEquals("LOCAL_MAINTENANCE", denied.code());
            assertEquals(503, denied.status().value());
            assertThrows(BusinessRuleException.class,
                    () -> commands.execute(CommandOperation.ORDERS_CREATE, "blocked-key", null,
                            Map.of(), actor -> {}, () -> { throw new AssertionError("business effect"); }));
            assertEquals(0, dispatcher.dispatchBatch(event -> { throw new AssertionError("delivery"); }));

            var quiesce = pool.submit(() -> maintenance.quiesce(token));
            assertThrows(TimeoutException.class, () -> quiesce.get(250, TimeUnit.MILLISECONDS));
            ticket.close();
            assertEquals(MaintenancePhase.QUIESCED, quiesce.get(10, TimeUnit.SECONDS).phase());
            assertEquals(MaintenancePhase.SNAPSHOTTING,
                    maintenance.advance(token, MaintenancePhase.SNAPSHOTTING).phase());
            assertEquals(MaintenancePhase.VERIFYING,
                    maintenance.advance(token, MaintenancePhase.VERIFYING).phase());
            maintenance.heartbeat(token);
            jdbc.update("UPDATE maintenance_state SET heartbeat_at = clock_timestamp() - "
                    + "INTERVAL '2 hours', lease_expires_at = clock_timestamp() - "
                    + "INTERVAL '1 hour' WHERE singleton_id = 1");
            LocalWorkRegistry restartedRegistry = new LocalWorkRegistry(jdbc);
            MaintenanceService restarted = new MaintenanceService(jdbc, manager,
                    restartedRegistry);
            assertTrue(restarted.status().blocked());
            assertEquals(MaintenancePhase.VERIFYING, restarted.status().phase());
            assertEquals(null, restartedRegistry.tryEnter());
            BusinessMutationInterceptor restartedBarrier = new BusinessMutationInterceptor(jdbc);
            assertThrows(BusinessRuleException.class,
                    () -> new TransactionTemplate(manager).execute(status -> {
                        restartedBarrier.admit();
                        return null;
                    }));
            assertThrows(BusinessRuleException.class,
                    () -> new TransactionTemplate(manager).execute(status -> { barrier.admit(); return null; }));
            assertThrows(BusinessRuleException.class, () -> restarted.prepare("another-host"));
            assertThrows(BusinessRuleException.class,
                    () -> maintenance.release(UUID.randomUUID(), true));
            assertThrows(BusinessRuleException.class, () -> maintenance.release(token, false));
            assertThrows(BusinessRuleException.class, () -> maintenance.release(token, true));
            assertThrows(BusinessRuleException.class, () -> maintenance.heartbeat(token));
            assertThrows(BusinessRuleException.class,
                    () -> maintenance.controlledRecovery(false, "READER_STILL_ACTIVE"));
            // Start a separate application context against the durable blocked
            // database, as a restarted app would do after a process crash.
            try (ConfigurableApplicationContext restartedApp =
                    new SpringApplicationBuilder(RowadApplication.class)
                            .profiles("test")
                            .properties("server.port=0", "management.server.port=0",
                                    "ROWAD_MAINTENANCE_CONTROL_TOKEN=" + LOCAL_SECRET)
                            .run()) {
                assertEquals(MaintenancePhase.VERIFYING,
                        restartedApp.getBean(MaintenanceService.class).status().phase());
                assertEquals(null,
                        restartedApp.getBean(LocalWorkRegistry.class).tryEnter());
                assertThrows(BusinessRuleException.class,
                        () -> new TransactionTemplate(
                                restartedApp.getBean(PlatformTransactionManager.class))
                                .execute(status -> {
                                    restartedApp.getBean(BusinessMutationInterceptor.class)
                                            .admit();
                                    return null;
                                }));
            }
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM maintenance_state",
                    Integer.class)); // reads remain available
            maintenance.controlledRecovery(true, "BACKUP_READER_STOPPED");
            assertEquals(MaintenancePhase.IDLE, maintenance.status().phase());
            new TransactionTemplate(manager).executeWithoutResult(status -> barrier.admit());
        } finally {
            releaseTransaction.countDown();
            ticket.close();
            pool.shutdownNow();
        }
    }

    @Test void quiescedStateAllowsOrdinaryLoginAndReportReadsButNotOneUseCredentialWrites() {
        UUID ordinary = UUID.randomUUID();
        UUID oneUse = UUID.randomUUID();
        String ordinaryName = "maint" + ordinary.toString().replace("-", "");
        String oneUseName = "maint" + oneUse.toString().replace("-", "");
        char[] credential = "Maintenance-Pass-2026!".toCharArray();
        String hash = passwords.hash(credential);
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password) VALUES (?,?,?,'Test',?,false)",
                ordinary, ordinaryName, ordinaryName, hash);
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,"
                + "password_hash,must_change_password,temporary_credential_one_use,"
                + "temporary_credential_expires_at) "
                + "VALUES (?,?,?,'Test',?,true,true,clock_timestamp() + INTERVAL '1 hour')",
                oneUse, oneUseName, oneUseName, hash);
        UUID token = null;
        try {
            token = maintenance.prepare("session-read-test");
            maintenance.quiesce(token);
            assertEquals(ordinary, authentication.authenticate(ordinaryName, credential).id());
            BusinessRuleException denied = assertThrows(BusinessRuleException.class,
                    () -> authentication.authenticate(oneUseName, credential));
            assertEquals("LOCAL_MAINTENANCE", denied.code());
            assertEquals(null, jdbc.queryForObject("SELECT temporary_credential_used_at "
                    + "FROM app_user WHERE id=?", java.sql.Timestamp.class, oneUse));
            var period = periods.resolve(ReportType.ORDER_REGISTER,
                    ReportPeriodResolver.DateBasis.CREATION, null, null);
            assertNotNull(reports.orderRegister(period, null, null, null).rows());
            assertEquals("LOCAL_MAINTENANCE", assertThrows(BusinessRuleException.class,
                    reportExpiry::discardExpired).code());
        } finally {
            if (token != null) maintenance.release(token, true);
            jdbc.update("DELETE FROM app_user WHERE id IN (?,?)", ordinary, oneUse);
        }
    }

    @Test
    void localControlRejectsMissingWrongAndNonLoopbackCredentials() throws Exception {
        String url = "http://127.0.0.1:" + port + "/internal/maintenance";
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest missing = HttpRequest.newBuilder(URI.create(url)).GET().build();
        assertEquals(403, client.send(missing, HttpResponse.BodyHandlers.ofString()).statusCode());
        HttpRequest wrong = HttpRequest.newBuilder(URI.create(url))
                .header("X-Rowad-Maintenance-Key", "wrong").GET().build();
        assertEquals(403, client.send(wrong, HttpResponse.BodyHandlers.ofString()).statusCode());
        HttpRequest correct = HttpRequest.newBuilder(URI.create(url))
                .header("X-Rowad-Maintenance-Key", LOCAL_SECRET).GET().build();
        HttpResponse<String> response = client.send(correct, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.body().contains("IDLE"));
        HttpRequest summary = HttpRequest.newBuilder(URI.create(url + "/summary"))
                .header("X-Rowad-Maintenance-Key", LOCAL_SECRET).GET().build();
        HttpResponse<String> summaryResponse = client.send(summary, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, summaryResponse.statusCode(), summaryResponse.body());
        assertTrue(summaryResponse.body().contains("NOT_CONFIGURED"));
        assertTrue(summaryResponse.body().contains("businessReadiness"));
        assertTrue(!summaryResponse.body().contains(LOCAL_SECRET));

        MockHttpServletRequest lan = new MockHttpServletRequest();
        lan.setRemoteAddr("192.168.10.20");
        lan.setLocalAddr("172.18.0.2");
        lan.addHeader("X-Rowad-Maintenance-Key", LOCAL_SECRET);
        assertThrows(AccessDeniedException.class, () -> control.status(lan));
        assertEquals(MaintenancePhase.IDLE, maintenance.status().phase());

        HttpRequest prepare = HttpRequest.newBuilder(URI.create(url + "/prepare"))
                .header("X-Rowad-Maintenance-Key", LOCAL_SECRET)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"ownerId\":\"test-http-host\"}"))
                .build();
        HttpResponse<String> prepared = client.send(prepare, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, prepared.statusCode(), prepared.body());
        UUID token = UUID.fromString(mapper.readTree(prepared.body()).get("token").asText());
        HttpRequest quiesce = HttpRequest.newBuilder(URI.create(url + "/quiesce"))
                .header("X-Rowad-Maintenance-Key", LOCAL_SECRET)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"token\":\"" + token + "\"}"))
                .build();
        assertEquals(200, client.send(quiesce, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(MaintenancePhase.QUIESCED, maintenance.status().phase());
        HttpRequest release = HttpRequest.newBuilder(URI.create(url + "/release"))
                .header("X-Rowad-Maintenance-Key", LOCAL_SECRET)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"token\":\"" + token
                        + "\",\"confirmedNoBackupReader\":true}"))
                .build();
        assertEquals(200, client.send(release, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(MaintenancePhase.IDLE, maintenance.status().phase());
    }

    @Test
    void readinessAndLivenessAreSanitizedOnInternalManagementPortOnly() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        String base = "http://127.0.0.1:" + managementPort + "/actuator/health/";
        HttpResponse<String> ready = client.send(HttpRequest.newBuilder(
                URI.create(base + "readiness")).GET().build(), HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> live = client.send(HttpRequest.newBuilder(
                URI.create(base + "liveness")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, ready.statusCode(), ready.body());
        assertEquals(200, live.statusCode(), live.body());
        assertTrue(ready.body().contains("UP"));
        assertTrue(!ready.body().contains("schemaVersion"));
        assertTrue(!ready.body().contains("jdbc:"));
        HttpResponse<String> mainPort = client.send(HttpRequest.newBuilder(URI.create(
                "http://127.0.0.1:" + port + "/actuator/health/readiness")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(mainPort.statusCode() != 200);
    }
}

package com.rowad;

import com.rowad.testing.DisposableDatabaseGuard;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

/** Native PostgreSQL and separate application JVMs; never a production target. */
@EnabledIfEnvironmentVariable(named = "ROWAD_STARTUP_RESILIENCE_RUN_ID", matches = "[a-f0-9]{32}")
class MigrationStartupResilienceTests {
    private Path root;
    private String database;
    private final Properties evidence = new Properties();
    private final List<Process> applications = new ArrayList<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private int observation;
    private record Application(Process process, int businessPort, int managementPort, String name) {}

    private String url() { return "jdbc:postgresql://127.0.0.1:55435/" + database; }
    private Connection connect(String db, String user) throws Exception {
        assertTrue(db.equals("rowad_test_0205") || db.equals(database));
        var connection = DriverManager.getConnection("jdbc:postgresql://127.0.0.1:55435/" + db,
                user, "disposable-trust-only");
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("SHOW data_directory")) {
            assertTrue(rows.next());
            assertEquals(Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath(),
                    Path.of(rows.getString(1)).toRealPath());
        } catch (Throwable failure) { connection.close(); throw failure; }
        return connection;
    }
    private void execute(String sql) throws Exception {
        try (var connection = connect(database, "postgres"); var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
    private String scalar(String sql) throws Exception {
        try (var connection = connect(database, "postgres"); var statement = connection.createStatement();
                var rows = statement.executeQuery(sql)) { assertTrue(rows.next()); return rows.getString(1); }
    }
    private Flyway flyway(int version) {
        return Flyway.configure().dataSource(url(), "rowad_migrator", "disposable-trust-only")
                .locations("classpath:db/migration").target(MigrationVersion.fromVersion("" + version))
                .cleanDisabled(true).outOfOrder(false).load();
    }
    private void save() throws Exception {
        try (var out = Files.newOutputStream(root.resolve("qualification.xml"))) {
            evidence.storeToXML(out, "Migration/startup resilience qualification", "UTF-8");
        }
    }
    private String hash(Path file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }
    private static int port() throws Exception {
        try (var socket = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }
    private static boolean tcp(int port) {
        try (var socket = new Socket()) { socket.connect(new InetSocketAddress("127.0.0.1", port), 500); return true; }
        catch (Exception unavailable) { return false; }
    }
    private int readiness(Application app, String phase) throws Exception {
        int status = 0; String body = "NO_HTTP_RESPONSE";
        try {
            var response = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                    + app.managementPort + "/actuator/health/readiness")).timeout(Duration.ofSeconds(15))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            status = response.statusCode(); body = response.body();
        } catch (java.io.IOException unavailable) {
            body = unavailable.getClass().getSimpleName();
        }
        String key = "observation." + (++observation);
        evidence.setProperty(key + ".phase", phase);
        evidence.setProperty(key + ".databaseTcp", "" + tcp(55435));
        evidence.setProperty(key + ".managementTcp", "" + tcp(app.managementPort));
        evidence.setProperty(key + ".httpStatus", "" + status);
        evidence.setProperty(key + ".body", body);
        evidence.setProperty(key + ".atUtc", Instant.now().toString()); save();
        assertFalse(body.contains("jdbc:") || body.contains("disposable-trust-only"), "Sanitized health response");
        return status;
    }
    private void await(BooleanSupplier condition, int seconds, String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(200);
        assertTrue(condition.getAsBoolean(), message);
    }
    private Application start(String name) throws Exception {
        int business = port(), management = port();
        while (management == business) management = port();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var args = new ArrayList<>(List.of("-cp", classpath, "com.rowad.testing.StartupResilienceProbe",
                "--spring.profiles.active=test", "--server.address=127.0.0.1", "--server.port=" + business,
                "--management.server.address=127.0.0.1", "--management.server.port=" + management,
                "--spring.datasource.url=" + url(), "--spring.flyway.url=" + url(),
                "--spring.datasource.username=rowad_runtime", "--spring.flyway.user=rowad_migrator",
                "--spring.datasource.password=disposable-trust-only", "--spring.flyway.password=disposable-trust-only",
                "--rowad.storage.host-reserve-bytes=0", "--rowad.storage.backup-forecast-bytes=0"));
        Path argumentFile = root.resolve(name + "-arguments.txt");
        // Java argument files avoid the Windows native command-line length limit.
        Files.writeString(argumentFile, args.stream().map(a -> "\"" + a.replace("\\", "/")
                .replace("\"", "\\\"") + "\"").collect(java.util.stream.Collectors.joining("\n")));
        Path java = Path.of(System.getenv("JAVA_HOME"), "bin/java.exe").toRealPath();
        assertTrue(java.startsWith(Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).getParent().resolve("tools/java")));
        var builder = new ProcessBuilder(java.toString(), "@" + argumentFile).directory(root.toFile())
                .redirectErrorStream(true).redirectOutput(root.resolve(name + ".log").toFile());
        builder.environment().put("ROWAD_MAINTENANCE_CONTROL_TOKEN", "disposable-startup-probe-only-token-2026");
        Process process = builder.start(); applications.add(process);
        evidence.setProperty(name + ".pid", "" + process.pid());
        evidence.setProperty(name + ".businessPort", "" + business);
        evidence.setProperty(name + ".managementPort", "" + management);
        evidence.setProperty(name + ".argumentsSha256", hash(argumentFile)); save();
        return new Application(process, business, management, name);
    }
    private void ready(Application app) throws Exception {
        await(() -> {
            if (!app.process.isAlive()) return true;
            try { return readiness(app, "waiting-for-usable-startup") == 200; }
            catch (Exception failure) { throw new RuntimeException(failure); }
        }, 120, "Application reaches an observable startup result");
        assertTrue(app.process.isAlive(), "Startup failed: " + Files.readString(root.resolve(app.name + ".log")));
        assertEquals(200, readiness(app, "usable-startup"));
        assertEquals("47", scalar("SELECT max(version::int) FROM flyway_schema_history WHERE success"));
        assertTrue(flyway(47).validateWithResult().validationSuccessful);
        try (var c = DriverManager.getConnection(url(), "rowad_runtime", "disposable-trust-only");
                var s = c.createStatement()) {
            for (String table : List.of("sales_order", "order_payment", "production_task", "complaint",
                    "complaint_attachment", "order_review_event", "report_job_dataset", "maintenance_state")) {
                try (var ignored = s.executeQuery("SELECT * FROM " + table + " LIMIT 1")) { }
            }
        }
        evidence.setProperty("usableBusinessSchema", "true"); save();
    }
    private void stop(Application app) throws Exception {
        if (app.process.isAlive()) app.process.destroy();
        if (!app.process.waitFor(20, TimeUnit.SECONDS)) {
            app.process.destroyForcibly(); assertTrue(app.process.waitFor(20, TimeUnit.SECONDS));
        }
        evidence.setProperty(app.name + ".exitCode", "" + app.process.exitValue());
        evidence.setProperty(app.name + ".logSha256", hash(root.resolve(app.name + ".log"))); save();
    }
    private void failedStartup(Application app) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
        while (app.process.isAlive() && System.nanoTime() < deadline) {
            assertNotEquals(200, readiness(app, "incompatible-startup")); Thread.sleep(200);
        }
        assertFalse(app.process.isAlive(), "Incompatible startup must terminate unsuccessfully");
        assertNotEquals(0, app.process.exitValue(), "Failed startup cannot report native success");
        assertNotEquals(200, readiness(app, "failed-startup")); stop(app);
    }
    private String history() throws Exception {
        return scalar("SELECT coalesce(jsonb_agg(to_jsonb(h) ORDER BY installed_rank)::text,'[]') FROM flyway_schema_history h");
    }
    private String definitions() throws Exception {
        return scalar("SELECT jsonb_agg(jsonb_build_object('table',c.conrelid::regclass::text,'name',c.conname,"
                + "'definition',pg_get_constraintdef(c.oid)) ORDER BY c.conrelid::regclass::text,c.conname)::text "
                + "FROM pg_constraint c JOIN pg_namespace n ON n.oid=c.connamespace WHERE n.nspname='public'");
    }
    private void interrupted(int kind) throws Exception {
        flyway(41).migrate();
        String beforeHistory = history(), beforeDefinitions = definitions();
        Files.writeString(root.resolve("history-before.txt"), beforeHistory);
        Files.writeString(root.resolve("constraints-before.txt"), beforeDefinitions);
        var appName = "interrupted-startup";
        try (var blocker = connect(database, "postgres"); var statement = blocker.createStatement()) {
            blocker.setAutoCommit(false); statement.execute("LOCK TABLE order_payment IN ACCESS EXCLUSIVE MODE");
            Application app = start(appName);
            final int[] pid = {0};
            await(() -> {
                try {
                    String value = scalar("SELECT coalesce(max(a.pid),0) FROM pg_stat_activity a "
                            + "WHERE a.datname='" + database + "' AND a.usename='rowad_migrator' AND a.wait_event_type='Lock' "
                            + "AND EXISTS(SELECT 1 FROM pg_locks l WHERE l.pid=a.pid AND l.relation='sales_order'::regclass "
                            + "AND l.mode='AccessExclusiveLock' AND l.granted) "
                            + "AND EXISTS(SELECT 1 FROM pg_locks l WHERE l.pid=a.pid AND l.relation='order_payment'::regclass AND NOT l.granted)");
                    pid[0] = Integer.parseInt(value); return pid[0] > 0 || !app.process.isAlive();
                } catch (Exception failure) { throw new RuntimeException(failure); }
            }, 90, "Actual V42 DDL reaches the controlled later-table lock");
            assertTrue(app.process.isAlive()); assertTrue(pid[0] > 0);
            evidence.setProperty("interruptedBackendPid", "" + pid[0]);
            evidence.setProperty("firstDdlLockGranted", "true");
            evidence.setProperty("laterDdlLockWaiting", "true");
            assertNotEquals(200, readiness(app, "migration-uncommitted-and-blocked"));
            if (kind == 3) { app.process.destroyForcibly(); }
            else {
                String function = kind == 1 ? "pg_cancel_backend" : "pg_terminate_backend";
                assertEquals("t", scalar("SELECT " + function + "(pid) FROM pg_stat_activity WHERE pid=" + pid[0]
                        + " AND datname='" + database + "' AND usename='rowad_migrator'"));
            }
            // A dead client can remain undiscovered while PostgreSQL waits on a
            // lock. Release our test lock so the server can observe the closed
            // socket and roll back; do not mistake that wait for a failed crash.
            failedStartup(app);
            blocker.rollback();
            await(() -> {
                try { return "0".equals(scalar("SELECT count(*) FROM pg_stat_activity WHERE pid=" + pid[0])); }
                catch (Exception failure) { throw new RuntimeException(failure); }
            }, 20, "Interrupted backend has exited");
        }
        assertEquals(beforeHistory, history(), "No successful/failed/partial V42 history on rollback");
        assertEquals(beforeDefinitions, definitions(), "Earlier V42 constraint DDL rolls back completely");
        evidence.setProperty("transactionRollback", "PASS"); save();
        Application retry = start("retry-startup"); ready(retry);
        assertEquals("47", scalar("SELECT count(*) FROM flyway_schema_history"));
        String afterHistory = history(); stop(retry);
        Application repeat = start("repeat-startup"); ready(repeat);
        assertEquals(afterHistory, history(), "Retry and repeat do not duplicate migration history"); stop(repeat);
        evidence.setProperty("retryAndIdempotence", "PASS");
    }
    private void incompatible(int kind) throws Exception {
        flyway(47).migrate();
        String beforeHistory = history();
        if (kind == 4) execute("UPDATE flyway_schema_history SET checksum=checksum+1 WHERE version='46'");
        else execute("ALTER TABLE production_task RENAME COLUMN number_value TO incompatible_number_value");
        Application invalid = start("incompatible-startup"); failedStartup(invalid);
        String log = Files.readString(root.resolve("incompatible-startup.log"));
        assertTrue(kind == 4 ? log.contains("checksum") : log.contains("missing column [number_value]")
                && log.contains("table [production_task]"),
                "Failure must be the actual incompatible schema: " + log);
        evidence.setProperty("incompatibleStartupRejected", "PASS");
        if (kind == 4) execute("UPDATE flyway_schema_history SET checksum=checksum-1 WHERE version='46'");
        else execute("ALTER TABLE production_task RENAME COLUMN incompatible_number_value TO number_value");
        assertEquals(beforeHistory, history());
        Application retry = start("compatible-retry"); ready(retry); stop(retry);
        evidence.setProperty("compatibleRetry", "PASS");
    }
    private void runtimeUnavailable(int kind) throws Exception {
        flyway(47).migrate(); Application app = start("running-application"); ready(app);
        int observed;
        try {
            if (kind == 6) execute("ALTER TABLE complaint RENAME TO unavailable_complaint");
            else if (kind == 7) execute("REVOKE SELECT ON complaint FROM rowad_runtime");
            else {
                execute("REVOKE CONNECT ON DATABASE " + database + " FROM PUBLIC, rowad_runtime");
                execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname='" + database
                        + "' AND usename='rowad_runtime'");
            }
            try (var connection = DriverManager.getConnection(url(), "rowad_runtime", "disposable-trust-only");
                    var statement = connection.createStatement()) {
                assertThrows(java.sql.SQLException.class, () -> statement.executeQuery("SELECT * FROM complaint LIMIT 1"));
            } catch (java.sql.SQLException refusedConnection) { assertEquals(8, kind); }
            assertTrue(tcp(55435)); assertTrue(tcp(app.managementPort));
            observed = readiness(app, "business-schema-or-database-unusable");
            evidence.setProperty("unusableReadinessHttpStatus", "" + observed);
            evidence.setProperty("tcpAloneInsufficient", "" + (observed == 503)); save();
        } finally {
            if (kind == 6) execute("ALTER TABLE unavailable_complaint RENAME TO complaint");
            else if (kind == 7) execute("GRANT SELECT ON complaint TO rowad_runtime");
            else execute("GRANT CONNECT ON DATABASE " + database + " TO PUBLIC");
            ready(app); stop(app);
            evidence.setProperty("repairedDatabaseReady", "PASS"); save();
        }
        assertEquals(503, observed, "Readiness must be false while business schema/database is unusable even with TCP reachable");
    }
    private void jdbcSchemaUnavailableAtStartup() throws Exception {
        flyway(47).migrate();
        execute("ALTER TABLE complaint RENAME TO unavailable_complaint");
        assertTrue(flyway(47).validateWithResult().validationSuccessful,
                "Flyway checksum history alone does not inspect JDBC business tables");
        Application app = start("jdbc-incompatible-startup");
        final int[] observed = {0};
        try {
            await(() -> {
                if (!app.process.isAlive()) return true;
                try { observed[0] = readiness(app, "jdbc-business-schema-unusable-at-startup"); }
                catch (Exception failure) { throw new RuntimeException(failure); }
                return observed[0] == 200 || observed[0] == 503;
            }, 120, "JDBC-incompatible startup has an observable readiness outcome");
            try (var c = DriverManager.getConnection(url(), "rowad_runtime", "disposable-trust-only");
                    var s = c.createStatement()) {
                assertThrows(java.sql.SQLException.class, () -> s.executeQuery("SELECT * FROM complaint LIMIT 1"));
            }
            if (!app.process.isAlive()) {
                assertNotEquals(0, app.process.exitValue());
                assertTrue(Files.readString(root.resolve(app.name + ".log")).contains("complaint"));
            }
            evidence.setProperty("unusableReadinessHttpStatus", "" + observed[0]); save();
        } finally {
            execute("ALTER TABLE unavailable_complaint RENAME TO complaint");
            if (app.process.isAlive()) ready(app);
            else { Application retry = start("jdbc-compatible-retry"); ready(retry); stop(retry); }
            stop(app); evidence.setProperty("repairedDatabaseReady", "PASS"); save();
        }
        assertNotEquals(200, observed[0], "Startup must not report ready with an unusable JDBC business schema");
    }
    @ParameterizedTest(name = "startup resilience case {0}")
    @ValueSource(ints = {1,2,3,4,5,6,7,8,9})
    void qualification(int kind) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        String run = System.getenv("ROWAD_STARTUP_RESILIENCE_RUN_ID");
        database = "rowad_startup_" + run.substring(0,8) + "_" + kind;
        root = Path.of(System.getenv("ROWAD_TEST_EVIDENCE_DIR")).toRealPath().resolve("startup-" + kind);
        assertTrue(root.startsWith(Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).getParent()));
        Files.createDirectory(root);
        evidence.setProperty("case", "" + kind);
        evidence.setProperty("scenario", List.of("cancel migration SQL", "terminate migration connection",
                "kill application JVM mid-migration", "checksum-incompatible startup", "Hibernate-incompatible startup",
                "running business table absent", "running business table grant absent", "database connection refused",
                "JDBC-only business schema incompatible at startup").get(kind-1));
        evidence.setProperty("result", "RUNNING"); evidence.setProperty("productionTouched", "false");
        evidence.setProperty("h2Substitution", "false"); save();
        try {
            try (var c = connect("rowad_test_0205", "postgres"); var s = c.createStatement()) {
                s.execute("CREATE DATABASE " + database + " OWNER rowad_migrator");
            }
            execute("GRANT USAGE ON SCHEMA public TO rowad_runtime");
            if (kind <= 3) interrupted(kind);
            else if (kind <= 5) incompatible(kind);
            else if (kind <= 8) runtimeUnavailable(kind);
            else jdbcSchemaUnavailableAtStartup();
            evidence.setProperty("result", "PASS");
        } catch (Throwable failure) {
            evidence.setProperty("result", "FAIL"); evidence.setProperty("failure", failure.toString()); throw failure;
        } finally {
            for (var process : applications) {
                if (process.isAlive()) { process.destroyForcibly(); assertTrue(process.waitFor(20, TimeUnit.SECONDS)); }
            }
            try (var c = connect("rowad_test_0205", "postgres"); var s = c.createStatement()) {
                // Fixed unique run names, verified physical server; never DROP ... FORCE.
                s.execute("DROP DATABASE IF EXISTS " + database);
            }
            evidence.setProperty("ownedCleanup", "PASS"); evidence.setProperty("completedAtUtc", Instant.now().toString()); save();
        }
    }
}

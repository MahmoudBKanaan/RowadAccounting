package com.rowad.identity;

import com.rowad.testing.DisposableDatabaseGuard;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Malformed JSON must fail at the HTTPS boundary without changing orders or numbers. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIfEnvironmentVariable(named = "ROWAD_COMMERCIAL_LOCKS_RUN_ID", matches = "[a-f0-9]{32}")
class OrderInputValidationApiTests {
    private static final String TLS_PASSWORD = "Manager-TLS-Test-2026!";
    private static Path keyStore;
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordService passwords;
    @Autowired ObjectMapper json;
    private UUID employee, item, order;
    private HttpClient client;

    @DynamicPropertySource static void isolatedInputs(DynamicPropertyRegistry properties) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        Path root = Path.of(System.getenv("ROWAD_COMMERCIAL_LOCKS_ROOT")).toRealPath();
        assertEquals(Path.of("C:/RowadBuildCache/disposable/commercial-locks").toRealPath(), root.getParent());
        assertEquals(root.resolve("cluster"), Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath());
        assertEquals(System.getenv("ROWAD_COMMERCIAL_LOCKS_RUN_ID"), Files.readString(root.resolve("ROWAD_FRESH_MIGRATION.marker")).trim());
        keyStore = root.resolve("loopback.p12").toRealPath();
        properties.add("server.ssl.enabled", () -> true);
        properties.add("server.ssl.key-store", () -> keyStore.toUri().toString());
        properties.add("server.ssl.key-store-type", () -> "PKCS12");
        properties.add("server.ssl.key-store-password", () -> TLS_PASSWORD);
    }

    @BeforeEach void prepare() throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        employee = UUID.randomUUID(); item = UUID.randomUUID();
        String username = "input_" + employee.toString().replace("-", "");
        String password = "Aa1!" + UUID.randomUUID();
        jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES (?,?,?,'Input regression',?,false)", employee, username, username, passwords.hash(password.toCharArray()));
        jdbc.update("INSERT INTO user_role(id,user_id,role_id) SELECT ?,?,id FROM app_role WHERE code='EMPLOYEE'", UUID.randomUUID(), employee);
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES (?,'Input regression item',?,'PRODUCT','قطعة',115.00,true)", item, UUID.fromString("00000000-0000-4000-8000-000000000001"));
        KeyStore trust = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(keyStore)) { trust.load(input, TLS_PASSWORD.toCharArray()); }
        var factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); factory.init(trust);
        SSLContext tls = SSLContext.getInstance("TLS"); tls.init(null, factory.getTrustManagers(), null);
        client = HttpClient.newBuilder().sslContext(tls).cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(10)).build();
        status(send("POST", "/api/v1/auth/login", Map.of("username", username, "password", password), null), 200);
        var created = send("POST", "/api/v1/orders", body(), null); status(created, 201);
        order = UUID.fromString(object(created.body()).get("id").toString());
    }

    @AfterEach void retire() { jdbc.update("UPDATE app_user SET active=false WHERE id=?", employee); }

    @ParameterizedTest
    @CsvSource({"discount,0.5", "discount,5.5", "discount,10.5", "itemCount,1.1", "itemCount,2.9", "lineDiscount,0.5", "lineDiscount,5.5", "quantity,1.1"})
    void fractionalOrNumericInputsAreNeverSilentlyConverted(String field, double value) throws Exception {
        String before = businessState();
        for (String operation : List.of("preview", "create", "update")) {
            var body = body();
            if (field.equals("discount")) body.put("discountPercent", value);
            else if (field.equals("quantity")) line(body).put("quantity", value);
            else line(body).put("configuration", field.equals("itemCount")
                    ? Map.of("itemCount", value) : Map.of("itemCount", 1, "discountPercent", value));
            status(operation(operation, body), 400);
            assertEquals(before, businessState(), operation + ": " + field);
        }
    }

    @ParameterizedTest @CsvSource({"123", "12.5", "true", "false"})
    void customerNameRequiresAJsonString(String literal) throws Exception {
        String before = businessState();
        for (String operation : List.of("create", "update")) {
            var body = body(); body.put("customerName", json.readValue(literal, Object.class));
            status(operation(operation, body), 400);
            assertEquals(before, businessState());
        }
    }

    @Test void nullLinesProduceAValidationResponseWithoutSideEffects() throws Exception {
        String before = businessState();
        for (String operation : List.of("preview", "create", "update")) {
            var body = body(); body.put("items", Arrays.asList((Object) null));
            status(operation(operation, body), 422);
            assertEquals(before, businessState());
        }
    }

    @Test void validIntegerDiscountAndExactDecimalStringsStillPreviewCreateAndUpdate() throws Exception {
        var preview = operation("preview", body()); status(preview, 200);
        assertEquals("80.00", object(preview.body()).get("grossTotal"));
        status(operation("create", body()), 201);
        var edited = body(); edited.put("customerName", "Valid edited customer");
        status(operation("update", edited), 200);
        assertEquals("Valid edited customer", jdbc.queryForObject("SELECT customer_name FROM sales_order WHERE id=?", String.class, order));
        assertEquals("80.00", jdbc.queryForObject("SELECT gross_total::text FROM sales_order WHERE id=?", String.class, order));
    }

    @Test void concurrentLineEditWaitsForPaymentAndThenObservesItsCommercialLock() throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        var executor = Executors.newSingleThreadExecutor();
        String before = jdbc.queryForObject("SELECT to_jsonb(l)::text FROM order_line l WHERE order_id=?", String.class, order);
        try (var payer = DriverManager.getConnection(System.getenv("ROWAD_DB_URL"), "rowad_runtime", "disposable-trust-only"); var sql = payer.createStatement()) {
            payer.setAutoCommit(false);
            UUID payment = UUID.randomUUID();
            sql.executeUpdate("INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,net_amount,vat_amount,gross_amount) VALUES ('" + payment + "','" + order + "','" + employee + "',CURRENT_TIMESTAMP,0.01,0.00,0.01)");
            var editorPid = new CompletableFuture<Integer>();
            var edit = executor.submit(() -> {
                try (var db = DriverManager.getConnection(System.getenv("ROWAD_DB_URL"), "rowad_runtime", "disposable-trust-only"); var statement = db.createStatement()) {
                    statement.execute("SET statement_timeout='15s'");
                    try (var row = statement.executeQuery("SELECT pg_backend_pid()")) { assertTrue(row.next()); editorPid.complete(row.getInt(1)); }
                    try { statement.executeUpdate("UPDATE order_line SET note='Concurrent rewrite' WHERE order_id='" + order + "'"); return "COMMITTED"; }
                    catch (java.sql.SQLException rejected) { return rejected.getSQLState(); }
                }
            });
            int pid = editorPid.get(10, TimeUnit.SECONDS);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            boolean waiting = false;
            while (!waiting && System.nanoTime() < deadline) {
                waiting = Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE pid=? AND wait_event_type='Lock')", Boolean.class, pid));
                if (!waiting) Thread.sleep(20);
            }
            assertTrue(waiting, "The editor must wait on the payer's parent-order lock");
            sql.executeUpdate("INSERT INTO receipt(id,payment_id,order_id,number_value,issued_by,issued_at,snapshot_json,snapshot_html,template_version) VALUES ('" + UUID.randomUUID() + "','" + payment + "','" + order + "',nextval('receipt_number_seq'),'" + employee + "',CURRENT_TIMESTAMP,'{}','Synthetic concurrency receipt','input-regression')");
            sql.executeUpdate("UPDATE sales_order SET status='PARTIALLY_PAID',version=version+1,updated_at=clock_timestamp() WHERE id='" + order + "'");
            payer.commit();
            assertEquals("23514", edit.get(10, TimeUnit.SECONDS));
            assertEquals(before, jdbc.queryForObject("SELECT to_jsonb(l)::text FROM order_line l WHERE order_id=?", String.class, order));
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM order_payment WHERE order_id=?", Integer.class, order));
        } finally { executor.shutdownNow(); assertTrue(executor.awaitTermination(20, TimeUnit.SECONDS)); }
    }

    private LinkedHashMap<String,Object> body() {
        var line = new LinkedHashMap<String,Object>();
        line.put("catalogItemId", item); line.put("catalogVersion", 0); line.put("quantity", "1.000"); line.put("unitPriceGross", "80.00");
        var body = new LinkedHashMap<String,Object>();
        body.put("customerName", "Input regression customer"); body.put("customerPhone", "0512345678");
        body.put("pricingMode", "MANUAL"); body.put("discountPercent", 0); body.put("items", List.of(line)); return body;
    }
    @SuppressWarnings("unchecked") private Map<String,Object> line(Map<String,Object> body) { return ((List<Map<String,Object>>) body.get("items")).getFirst(); }
    private HttpResponse<byte[]> operation(String operation, Map<String,Object> body) throws Exception {
        if (operation.equals("preview")) { body.remove("customerName"); body.remove("customerPhone"); return send("POST", "/api/v1/orders/preview", body, null); }
        if (operation.equals("update")) {
            for (Object candidate : (List<?>) body.get("items")) {
                if (candidate instanceof Map<?,?>) {
                    @SuppressWarnings("unchecked") var updateLine = (Map<String,Object>) candidate;
                    updateLine.put("refreshCatalog", false);
                }
            }
        }
        return send(operation.equals("create") ? "POST" : "PUT", "/api/v1/orders" + (operation.equals("update") ? "/" + order : ""), body, operation.equals("update") ? 0L : null);
    }
    private String businessState() throws Exception {
        var state = new LinkedHashMap<String,Object>();
        for (String table : List.of("sales_order", "order_line", "invoice", "receipt", "order_payment", "order_refund"))
            state.put(table, jdbc.queryForObject("SELECT coalesce(jsonb_agg(to_jsonb(t) ORDER BY id),'[]'::jsonb)::text FROM " + table + " t", String.class));
        try (var db = DriverManager.getConnection(System.getenv("ROWAD_DB_URL"), System.getenv("ROWAD_DB_MIGRATION_USER"), System.getenv("ROWAD_DB_MIGRATION_PASSWORD")); var statement = db.createStatement()) {
            db.setReadOnly(true);
            for (String sequence : List.of("order_number_seq", "invoice_number_seq", "receipt_number_seq"))
                try (var rows = statement.executeQuery("SELECT last_value,is_called FROM " + sequence)) { assertTrue(rows.next()); state.put(sequence, List.of(rows.getLong(1), rows.getBoolean(2))); }
        }
        return json.writeValueAsString(state);
    }
    private HttpResponse<byte[]> send(String method, String path, Map<String,?> body, Long version) throws Exception {
        String base = "https://127.0.0.1:" + port;
        var csrf = client.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/auth/csrf")).GET().build(), HttpResponse.BodyHandlers.ofByteArray()); status(csrf, 200);
        var token = object(csrf.body());
        var builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(45))
                .header(token.get("headerName").toString(), token.get("token").toString()).header("Origin", base)
                .header("Idempotency-Key", UUID.randomUUID().toString()).header("Content-Type", "application/json");
        if (version != null) builder.header("If-Match", "\"" + version + "\"");
        return client.send(builder.method(method, HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build(), HttpResponse.BodyHandlers.ofByteArray());
    }
    @SuppressWarnings("unchecked") private Map<String,Object> object(byte[] body) { return json.readValue(body, Map.class); }
    private void status(HttpResponse<byte[]> response, int expected) { assertEquals(expected, response.statusCode(), () -> new String(response.body(), java.nio.charset.StandardCharsets.UTF_8)); }
}

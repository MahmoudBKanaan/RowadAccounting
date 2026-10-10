package com.rowad;

import com.rowad.testing.DisposableDatabaseGuard;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in, whole-database copies on the physically guarded native test cluster. */
@EnabledIfEnvironmentVariable(named = "ROWAD_UPGRADE_MATRIX_RUN_ID", matches = "[a-f0-9]{32}")
class DatabaseUpgradeCopiesTests {
    private static final String USER = "00000000-1234-4000-8000-000000000001";
    private static final String OTHER = "00000000-1234-4000-8000-000000000002";
    private static final String ITEM = "00000000-1234-4000-8000-000000000003";
    private static final String CATEGORY = "00000000-0000-4000-8000-000000000001";
    private static String id(int n) { return String.format("00000000-5678-4000-8000-%012d", n); }
    private static String q(String s) { return "'" + s.replace("'", "''") + "'"; }
    private static String hash(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }
    private Path root;
    private final Properties evidence = new Properties();
    private int commandCount;

    private void initialize(int version) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        Path cluster = Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath();
        Path base = Path.of(System.getenv("ROWAD_TEST_EVIDENCE_DIR")).toRealPath();
        assertTrue(base.startsWith(cluster.getParent()));
        root = base.resolve("upgrade-v" + version);
        Files.createDirectory(root);
        evidence.setProperty("sourceVersion", Integer.toString(version));
        evidence.setProperty("targetVersion", "47");
        evidence.setProperty("startedAtUtc", Instant.now().toString());
        evidence.setProperty("result", "RUNNING");
        evidence.setProperty("syntheticHistoricalData", "true");
        evidence.setProperty("h2Substitution", "false");
        evidence.setProperty("triggerBypass", "false");
        save();
    }
    private void save() throws Exception {
        evidence.setProperty("nativeCommands", Integer.toString(commandCount));
        try (var out = Files.newOutputStream(root.resolve("qualification.xml"))) {
            evidence.storeToXML(out, "Isolated historical database copy qualification", "UTF-8");
        }
    }
    private String database(int version, String suffix) {
        String run = System.getenv("ROWAD_UPGRADE_MATRIX_RUN_ID");
        assertTrue(run.matches("[a-f0-9]{32}"));
        return "rowad_upgrade_" + run.substring(0, 8) + "_v" + version + "_" + suffix;
    }
    private Connection connect(String database, boolean owner) throws Exception {
        assertTrue(database.equals("rowad_test_0205") || database.matches(
                "rowad_upgrade_" + System.getenv("ROWAD_UPGRADE_MATRIX_RUN_ID").substring(0, 8)
                        + "_v(?:[1-9]|[1-3][0-9]|4[0-6])_(?:source|copy|negative)"));
        Connection c = DriverManager.getConnection("jdbc:postgresql://127.0.0.1:55435/" + database,
                owner ? "rowad_migrator" : "postgres", "disposable-trust-only");
        try (var s = c.createStatement(); var r = s.executeQuery("SHOW data_directory")) {
            assertTrue(r.next());
            assertEquals(Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath(),
                    Path.of(r.getString(1)).toRealPath());
        } catch (Throwable failure) { c.close(); throw failure; }
        return c;
    }
    private void create(String database) throws Exception {
        try (var c = connect("rowad_test_0205", false); var s = c.createStatement()) {
            s.execute("CREATE DATABASE " + database + " OWNER rowad_migrator");
        }
        try (var c = connect(database, true); var s = c.createStatement()) {
            s.execute("GRANT USAGE ON SCHEMA public TO rowad_runtime");
        }
    }
    private Flyway flyway(String database, int target) {
        return Flyway.configure().dataSource("jdbc:postgresql://127.0.0.1:55435/" + database,
                "rowad_migrator", "disposable-trust-only")
                .locations("classpath:db/migration").target(MigrationVersion.fromVersion("" + target))
                .cleanDisabled(true).outOfOrder(false).load();
    }
    private void nativeCommand(String name, String tool, List<String> args) throws Exception {
        Path executable = Path.of(System.getenv("ROWAD_UPGRADE_PGBIN"), tool + ".exe").toRealPath();
        assertTrue(executable.startsWith(Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR"))
                .getParent().resolve("tools/postgres").toRealPath()));
        List<String> command = new ArrayList<>(); command.add(executable.toString()); command.addAll(args);
        Path log = root.resolve(name + ".log");
        Files.writeString(root.resolve(name + "-command.txt"), String.join("\n", command));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        builder.environment().keySet().removeIf(k -> k.startsWith("PG"));
        Process process = builder.start();
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly(); process.waitFor(10, TimeUnit.SECONDS);
            fail("Native subprocess timed out: " + name);
        }
        commandCount++;
        evidence.setProperty(name + ".exitCode", Integer.toString(process.exitValue()));
        evidence.setProperty(name + ".logSha256", hash(Files.readAllBytes(log)));
        save();
        assertEquals(0, process.exitValue(), name + ": " + Files.readString(log));
    }
    private void copy(String donor, String destination) throws Exception {
        Path dump = root.resolve("source.dump");
        nativeCommand("pg-dump", "pg_dump", List.of("-h", "127.0.0.1", "-p", "55435",
                "-U", "postgres", "-d", donor, "--format=custom", "--file=" + dump));
        assertTrue(Files.size(dump) > 5);
        assertEquals("PGDMP", new String(Files.readAllBytes(dump), 0, 5, StandardCharsets.US_ASCII));
        evidence.setProperty("dumpSha256", hash(Files.readAllBytes(dump)));
        create(destination);
        nativeCommand("pg-restore", "pg_restore", List.of("-h", "127.0.0.1", "-p", "55435",
                "-U", "postgres", "-d", destination, "--exit-on-error", "--no-owner",
                "--role=rowad_migrator", dump.toString()));
        Path zip = root.resolve("historical-database.zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("source.dump")); Files.copy(dump, out); out.closeEntry();
        }
        evidence.setProperty("dumpZipSha256", hash(Files.readAllBytes(zip)));
        evidence.setProperty("copyMethod", "pg_dump custom + pg_restore into new database");
        save();
    }
    private boolean exists(String database) throws Exception {
        try (var c = connect("rowad_test_0205", false)) {
            return "1".equals(scalar(c, "SELECT count(*) FROM pg_database WHERE datname=" + q(database)));
        }
    }
    private void archiveAndRemove(String database, String name, boolean archive) throws Exception {
        if (!exists(database)) return;
        // connect() checks the actual server and restricts names to this unique test run.
        try (var ignored = connect(database, true)) { }
        if (archive) {
            Path dump = root.resolve(name + ".dump");
            nativeCommand(name + "-dump", "pg_dump", List.of("-h", "127.0.0.1", "-p", "55435", "-U", "postgres",
                    "-d", database, "--format=custom", "--file=" + dump));
            Path zip = root.resolve(name + ".zip");
            try (var out = new ZipOutputStream(Files.newOutputStream(zip))) {
                out.putNextEntry(new ZipEntry(name + ".dump")); Files.copy(dump, out); out.closeEntry();
            }
            evidence.setProperty(name + ".dumpSha256", hash(Files.readAllBytes(dump)));
            evidence.setProperty(name + ".zipSha256", hash(Files.readAllBytes(zip)));
        }
        try (var c = connect("rowad_test_0205", false); var s = c.createStatement()) {
            s.execute("DROP DATABASE " + database); // no FORCE; unexpected open connections fail cleanup
        }
        evidence.setProperty(name + ".ownedDatabaseRemoved", "true"); save();
    }
    private String scalar(Connection c, String query) throws Exception {
        try (var s = c.createStatement(); var r = s.executeQuery(query)) {
            assertTrue(r.next()); return r.getString(1);
        }
    }
    private List<String> tables(Connection c) throws Exception {
        List<String> names = new ArrayList<>();
        try (var s = c.createStatement(); var r = s.executeQuery(
                "SELECT tablename FROM pg_tables WHERE schemaname='public' ORDER BY tablename")) {
            while (r.next()) { assertTrue(r.getString(1).matches("[a-z_]+")); names.add(r.getString(1)); }
        }
        return names;
    }
    private String rows(Connection c, String table, String projection, String filter) throws Exception {
        return scalar(c, "SELECT coalesce(jsonb_agg(j ORDER BY j::text),'[]'::jsonb)::text FROM "
                + "(SELECT " + projection + " AS j FROM public." + table + " t " + filter + ") x");
    }
    private String completeSnapshot(String database) throws Exception {
        StringBuilder out = new StringBuilder();
        try (var c = connect(database, true)) {
            for (String table : tables(c)) out.append(table).append(':')
                    .append(rows(c, table, "to_jsonb(t)", "")).append('\n');
            try (var s = c.createStatement(); var r = s.executeQuery(
                    "SELECT sequencename FROM pg_sequences WHERE schemaname='public' ORDER BY sequencename")) {
                while (r.next()) {
                    String sequence = r.getString(1); assertTrue(sequence.matches("[a-z_]+"));
                    out.append(sequence).append(':').append(scalar(c,
                            "SELECT last_value::text||':'||is_called::text FROM " + sequence)).append('\n');
                }
            }
        }
        return out.toString();
    }
    private Map<String, String> businessSnapshot(String database, int version, boolean upgraded) throws Exception {
        Map<String, String> result = new LinkedHashMap<>();
        try (var c = connect(database, true)) {
            for (String table : tables(c)) {
                if (table.equals("flyway_schema_history") || table.equals("permission")
                        || table.equals("role_permission") || table.equals("manager_bootstrap")
                        || table.equals("catalog_item_option") || table.equals("catalog_category")
                        || table.equals("task_order_line_claim") && version < 32) continue;
                String filter = table.equals("catalog_item") ? "WHERE id=" + q(ITEM)
                        : table.equals("app_role") ? "WHERE code='UPGRADE_CUSTOM'"
                        : "";
                // Project exactly the historical columns, accounting only for V29's documented unit conversion.
                List<String> columns = new ArrayList<>();
                try (var old = connect(database(version, "source"), true);
                     var s = old.createStatement(); var r = s.executeQuery(
                            "SELECT column_name FROM information_schema.columns WHERE table_schema='public' "
                                    + "AND table_name=" + q(table) + " ORDER BY ordinal_position")) {
                    while (r.next()) columns.add(r.getString(1));
                }
                if (columns.isEmpty()) continue;
                if (table.equals("catalog_option")) {
                    try (var old = connect(database(version, "source"), true)) {
                        filter = "WHERE id IN (" + scalar(old, "SELECT coalesce(string_agg(quote_literal(id::text),','),'NULL') FROM catalog_option") + ")";
                    }
                }
                StringBuilder projection = new StringBuilder("jsonb_build_object(");
                for (String column : columns) {
                    String expression = "t." + column;
                    if (upgraded && table.equals("order_line") && (column.equals("length_m") || column.equals("width_m"))) {
                        expression = "(t." + column.replace("_m", "_cm") + "/100)::numeric(10,3)";
                    }
                    if (projection.length() > "jsonb_build_object(".length()) projection.append(',');
                    projection.append(q(column)).append(',').append(expression);
                }
                projection.append(')');
                result.put(table, rows(c, table, projection.toString(), filter));
            }
        }
        return result;
    }
    private void order(Statement s, int version, int n, boolean manual, boolean dimensions) throws Exception {
        String extras = version >= 23 ? ",manual_review_required" : "";
        String values = version >= 23 ? "," + manual : "";
        if (version >= 35) { extras += ",review_status"; values += "," + q(manual ? "PENDING" : "NONE"); }
        s.executeUpdate("INSERT INTO sales_order(id,number_value,created_by,customer_name,customer_phone,"
                + "pricing_mode,total_before_discount,discount_amount,net_amount,vat_amount,gross_total"
                + extras + ") VALUES(" + q(id(n)) + ",nextval('order_number_seq')," + q(USER)
                + ",'عميل ترقية','0500000000'," + q(manual ? "MANUAL" : "CATALOG") + ",115,0,100,15,115" + values + ")");
        extras = version >= 23 ? ",manual_price_used" : ""; values = version >= 23 ? "," + manual : "";
        if (version >= 23 && dimensions) {
            extras += version < 29 ? ",length_m,width_m" : ",length_cm,width_cm";
            values += version < 29 ? ",1.25,2.50" : ",125,250";
        }
        s.executeUpdate("INSERT INTO order_line(id,order_id,position,catalog_item_id,category_id,"
                + "category_code_snapshot,category_name_snapshot,kind_snapshot,name_snapshot,unit_snapshot,"
                + "catalog_price_gross_snapshot,applied_unit_price_gross,quantity,vat_rate_pct,"
                + "gross_before_discount,discount_amount,net_amount,vat_amount,gross_after_discount" + extras
                + ") VALUES(" + q(id(n + 100)) + "," + q(id(n)) + ",1," + q(ITEM) + "," + q(CATEGORY)
                + ",'PRINTING','الطباعة','PRODUCT','منتج تاريخي','قطعة',115,115,1,15,115,0,100,15,115" + values + ")");
    }
    private void payment(Statement s, int order, int n, String net, String vat, String gross) throws Exception {
        s.executeUpdate("INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,net_amount,vat_amount,gross_amount)"
                + " VALUES(" + q(id(n)) + "," + q(id(order)) + "," + q(OTHER) + ",CURRENT_TIMESTAMP,"
                + net + "," + vat + "," + gross + ")");
        s.executeUpdate("INSERT INTO receipt(id,payment_id,order_id,invoice_id,number_value,issued_by,issued_at,snapshot_json,"
                + "snapshot_html,template_version) VALUES(" + q(id(n + 1000)) + "," + q(id(n)) + ","
                + q(id(order)) + ",(SELECT invoice_id FROM sales_order WHERE id=" + q(id(order)) + "),nextval('receipt_number_seq')," + q(OTHER)
                + ",CURRENT_TIMESTAMP,'{\"historical\":true}','<p>Historical receipt</p>','upgrade-fixture')");
    }
    private void refund(Statement s, int order, int payment, int n) throws Exception {
        s.executeUpdate("INSERT INTO order_refund(id,order_id,payment_id,confirmed_by,refunded_at,net_amount,vat_amount,"
                + "gross_amount,note) VALUES(" + q(id(n)) + "," + q(id(order)) + "," + q(id(payment)) + ","
                + q(USER) + ",CURRENT_TIMESTAMP,100,15,115,'استرداد تاريخي')");
        s.executeUpdate("UPDATE sales_order SET status='REFUNDED',version=version+1 WHERE id=" + q(id(order)));
    }
    private void file(Statement s, int n) throws Exception {
        byte[] bytes = ("Historical attachment " + n).getBytes(StandardCharsets.UTF_8);
        Files.write(root.resolve("attachment-" + n + ".txt"), bytes);
        s.executeUpdate("INSERT INTO file_object(id,storage_key,original_name,byte_size,mime_classification,sha256,"
                + "uploader_id,verified_at) VALUES(" + q(id(n)) + "," + q(id(n + 10000))
                + ",'historical.txt'," + bytes.length + ",'text/plain'," + q(hash(bytes)) + "," + q(USER) + ",CURRENT_TIMESTAMP)");
    }
    private void task(Statement s, int version, int n, Integer linkedOrder) throws Exception {
        s.executeUpdate("INSERT INTO production_task(id,number_value,created_by,title,description,conditions) VALUES("
                + q(id(n)) + ",nextval('task_number_seq')," + q(USER) + ",'مهمة تاريخية','وصف تاريخي','شروط تاريخية')");
        file(s, n + 100);
        s.executeUpdate("INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position) VALUES("
                + q(id(n)) + "," + q(id(n + 100)) + "," + q(USER) + ",'DESIGN',1)");
        if (version >= 30 && linkedOrder != null) s.executeUpdate(
                "INSERT INTO task_order_line(task_id,order_line_id,position) VALUES(" + q(id(n)) + "," + q(id(linkedOrder + 100)) + ",1)");
    }
    private void fixture(String database, int version, boolean inheritedCatalogOnly) throws Exception {
        try (var c = connect(database, true); var s = c.createStatement()) {
            c.setAutoCommit(false);
            s.executeUpdate("INSERT INTO spring_session VALUES('" + id(8000) + "','" + id(8001)
                    + "',1,1,1800,1800001,'historical-user')");
            s.executeUpdate("INSERT INTO spring_session_attributes VALUES('" + id(8000) + "','fixture',decode('00ff01','hex'))");
            if (version >= 2) {
                for (String user : List.of(USER, OTHER)) s.executeUpdate("INSERT INTO app_user(id,username,normalized_username,"
                        + "display_name,password_hash,must_change_password) VALUES(" + q(user) + ","
                        + q("upgrade" + user.substring(user.length() - 1)) + "," + q("upgrade" + user.substring(user.length() - 1))
                        + ",'مستخدم تاريخي','fixture-only-noncredential',FALSE)");
                s.executeUpdate("UPDATE company_settings SET address='عنوان تاريخي مخصص',version=version+1");
                s.executeUpdate("INSERT INTO app_role(id,code,name_ar) VALUES(" + q(id(8002)) + ",'UPGRADE_CUSTOM','دور مخصص')");
                s.executeUpdate("INSERT INTO user_role(id,user_id,role_id) VALUES(" + q(id(8003)) + "," + q(USER) + "," + q(id(8002)) + ")");
                if (version >= 11) for (int n = 1; n <= 2; n++) s.executeUpdate(
                        "INSERT INTO user_role(id,user_id,role_id) SELECT " + q(id(8010 + n)) + ","
                                + q(n == 1 ? USER : OTHER) + ",id FROM app_role WHERE code='SYSTEM_MANAGER'");
            }
            if (version >= 3) {
                s.executeUpdate("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES("
                        + q(ITEM) + ",'منتج ترقية مخصص'," + q(CATEGORY) + ",'PRODUCT','قطعة',115,TRUE)");
                order(s, version, 10, false, true); order(s, version, 11, !inheritedCatalogOnly, false);
            }
            if (version >= 4) {
                for (int n : List.of(12, 13, 14)) {
                    order(s, version, n, n == 14 && !inheritedCatalogOnly, n == 12);
                    s.executeUpdate("INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,snapshot_json,"
                            + "snapshot_html,template_version) VALUES(" + q(id(n + 200)) + "," + q(id(n))
                            + ",nextval('invoice_number_seq')," + q(USER)
                            + ",CURRENT_TIMESTAMP,'{\"historical\":true}','<p>Historical preview</p>','upgrade-fixture')");
                    s.executeUpdate("UPDATE sales_order SET invoice_id=" + q(id(n + 200)) + " WHERE id=" + q(id(n)));
                    payment(s, n, n + 300, "100", "15", "115");
                    s.executeUpdate("UPDATE sales_order SET status='PAID',version=version+1 WHERE id=" + q(id(n)));
                    if (n == 13) refund(s, n, n + 300, n + 400);
                }
            }
            if (version >= 5) {
                task(s, version, 500, version >= 30 ? 12 : null);
                s.executeUpdate("INSERT INTO task_application_option(task_id,option_code,label_snapshot) SELECT "
                        + q(id(500)) + ",code,name_ar FROM application_option WHERE code='FOREX'");
                s.executeUpdate("UPDATE application_option SET name_ar='اسم مخصص بعد اللقطة' WHERE code='FOREX'");
                s.executeUpdate("UPDATE production_task SET status='IN_PROGRESS',assigned_technician_id=" + q(OTHER)
                        + ",started_at=CURRENT_TIMESTAMP,version=version+1 WHERE id=" + q(id(500)));
                s.executeUpdate("UPDATE production_task SET status='COMPLETED',ended_at=CURRENT_TIMESTAMP,version=version+1 WHERE id=" + q(id(500)));
                if (version >= 32) {
                    task(s, version, 501, 14);
                    s.executeUpdate("DELETE FROM production_task WHERE id=" + q(id(501)));
                }
            }
            if (version >= 35) {
                s.executeUpdate("UPDATE sales_order SET review_status='INVESTIGATING',review_note='سبب تاريخي',reviewed_by="
                        + q(USER) + ",reviewed_at=CURRENT_TIMESTAMP WHERE id=" + q(id(11)));
                s.executeUpdate("INSERT INTO order_review_event(id,order_id,actor_id,action,note,order_version) VALUES("
                        + q(id(600)) + "," + q(id(11)) + "," + q(USER) + ",'INVESTIGATE','سبب تاريخي',0)");
            }
            if (version >= 42) {
                for (int n : List.of(15, 16, 17)) {
                    order(s, version, n, false, false); payment(s, n, n + 700, "0.87", "0.13", "1.00");
                    s.executeUpdate("UPDATE sales_order SET status='PARTIALLY_PAID',version=version+1 WHERE id=" + q(id(n)));
                    if (n != 15) {
                        payment(s, n, n + 800, "7.83", "1.17", "9.00");
                        payment(s, n, n + 900, "91.30", "13.70", "105.00");
                        s.executeUpdate("UPDATE sales_order SET status='PAID',version=version+1 WHERE id=" + q(id(n)));
                        if (n == 17) refund(s, n, n + 700, n + 2000);
                    }
                }
            }
            if (version >= 44) {
                for (int n : List.of(700, 701, 702)) {
                    s.executeUpdate("INSERT INTO complaint(id,submitted_by,anonymous,type_code,title,body) VALUES("
                            + q(id(n)) + "," + q(USER) + ",TRUE,'BILLING','شكوى تاريخية','نص تاريخي')");
                    file(s, n + 100);
                    s.executeUpdate("INSERT INTO complaint_attachment(complaint_id,file_id,submitted_by,position) VALUES("
                            + q(id(n)) + "," + q(id(n + 100)) + "," + q(USER) + ",1)");
                    if (version >= 45 && n != 700) s.executeUpdate("UPDATE complaint SET status="
                            + q(n == 701 ? "ACCEPTED" : "REJECTED") + ",decision_reply='رد قرار تاريخي',decided_by="
                            + q(OTHER) + ",decided_at=CURRENT_TIMESTAMP,version=version+1 WHERE id=" + q(id(n)));
                }
            }
            c.commit();
        }
    }
    private void verifyFinal(String database, int originalVersion) throws Exception {
        try (var c = connect(database, true)) {
            assertEquals("47", scalar(c, "SELECT count(*) FROM flyway_schema_history WHERE success"));
            assertEquals("0", scalar(c, "SELECT count(*) FROM pg_constraint WHERE connamespace='public'::regnamespace AND NOT convalidated"));
            assertEquals("0", scalar(c, "SELECT count(*) FROM pg_index i JOIN pg_class c ON c.oid=i.indrelid WHERE c.relnamespace='public'::regnamespace AND (NOT indisvalid OR NOT indisready OR NOT indislive)"));
            assertEquals("0", scalar(c, "SELECT count(*) FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid WHERE c.relnamespace='public'::regnamespace AND NOT t.tgisinternal AND t.tgenabled<>'O'"));
            assertEquals("false", scalar(c, "SELECT has_schema_privilege('rowad_runtime','public','CREATE')::text"));
            assertEquals("true", scalar(c, "SELECT has_table_privilege('rowad_runtime','complaint','INSERT')::text"));
            assertEquals("true", scalar(c, "SELECT has_table_privilege('rowad_runtime','task_order_line','SELECT')::text"));
            if (originalVersion >= 3) {
                String review = originalVersion >= 23 && originalVersion <= 25 ? "false:NONE"
                        : originalVersion >= 35 ? "true:INVESTIGATING" : "true:PENDING";
                assertEquals(review, scalar(c,
                        "SELECT manual_review_required::text||':'||review_status FROM sales_order WHERE id=" + q(id(11))));
            }
            if (originalVersion >= 30) assertEquals(originalVersion >= 32 ? "2" : "1", scalar(c, "SELECT count(*) FROM task_order_line_claim"));
            if (originalVersion >= 5 && originalVersion < 30) assertEquals("0", scalar(c, "SELECT count(*) FROM task_order_line"));
            if (originalVersion >= 11) assertEquals("2", scalar(c, "SELECT count(*) FROM user_role ur JOIN app_role r ON r.id=ur.role_id WHERE r.code='SYSTEM_MANAGER'"));
            if (originalVersion >= 44) assertEquals("3", scalar(c, "SELECT count(*) FROM complaint_attachment a WHERE NOT EXISTS(SELECT 1 FROM task_attachment t WHERE t.file_id=a.file_id)"));
        }
    }
    private void negativeControls(int version, String donor, String destination) throws Exception {
        if (version == 46) {
            try (var c = connect(destination, true); var s = c.createStatement()) {
                String checksum = scalar(c, "SELECT checksum FROM flyway_schema_history WHERE version='1'");
                s.executeUpdate("UPDATE flyway_schema_history SET checksum=checksum # 1 WHERE version='1'");
                FlywayException failure = assertThrows(FlywayException.class, () -> flyway(destination, 47).validate());
                assertTrue(failure.getMessage().contains("checksum"), failure.getMessage());
                s.executeUpdate("UPDATE flyway_schema_history SET checksum=" + checksum + " WHERE version='1'");
            }
            flyway(destination, 47).validate();
            evidence.setProperty("changedAppliedChecksumRejected", "true");
        }
        if (version == 45) {
            String negative = database(45, "negative");
            try (var c = connect("rowad_test_0205", false); var s = c.createStatement()) {
                s.execute("CREATE DATABASE " + negative + " WITH TEMPLATE " + donor + " OWNER rowad_migrator");
            }
            try (var c = connect(negative, true); var s = c.createStatement()) {
                s.executeUpdate("UPDATE complaint SET decision_reply=NULL WHERE id=" + q(id(701)));
            }
            String before = completeSnapshot(negative);
            FlywayException failure = assertThrows(FlywayException.class, () -> flyway(negative, 46).migrate());
            assertTrue(failure.getMessage().contains("complaint_decision_complete"), failure.getMessage());
            assertEquals(before, completeSnapshot(negative), "Failed V46 must roll back without fabricated replies");
            flyway(negative, 45).validate();
            Files.writeString(root.resolve("invalid-v45-rejection.txt"), failure.toString());
            evidence.setProperty("invalidV45NullDecisionRejectedAndRolledBack", "true");
        }
    }
    static java.util.stream.IntStream historicalVersions() {
        String selected = System.getProperty("rowad.upgrade.sourceVersion");
        if (selected == null) return java.util.stream.IntStream.rangeClosed(1, 46);
        int version = Integer.parseInt(selected);
        if (version < 1 || version > 46) throw new IllegalArgumentException("Unsupported historical version");
        return java.util.stream.IntStream.of(version);
    }

    @ParameterizedTest(name = "whole database copy V{0} to V47")
    @MethodSource("historicalVersions")
    void upgradeEveryHistoricalCopy(int version) throws Exception {
        initialize(version);
        String donor = database(version, "source"), destination = database(version, "copy");
        String donorBefore = null;
        try {
            // V23-V25's polymorphic review trigger prevents new order commits.
            // Real databases at those prefixes can inherit catalog orders from V22;
            // V26 is their existing forward correction. Never bypass the old trigger.
            boolean inheritedCatalogOnly = version >= 23 && version <= 25;
            int seedVersion = inheritedCatalogOnly ? 22 : version;
            evidence.setProperty("fixtureSeedVersion", Integer.toString(seedVersion));
            evidence.setProperty("inheritedCatalogOnly", Boolean.toString(inheritedCatalogOnly));
            create(donor); flyway(donor, seedVersion).migrate();
            fixture(donor, seedVersion, inheritedCatalogOnly);
            flyway(donor, version).migrate(); flyway(donor, version).validate();
            donorBefore = completeSnapshot(donor);
            Files.writeString(root.resolve("source-before.txt"), donorBefore);
            evidence.setProperty("sourceBeforeSha256", hash(donorBefore.getBytes(StandardCharsets.UTF_8)));
            evidence.setProperty("stage", "COPY"); save();
            copy(donor, destination);
            assertEquals(donorBefore, completeSnapshot(destination), "Every source table, historical row and sequence must survive restore");
            evidence.setProperty("copyComplete", "true");
            Map<String,String> business = businessSnapshot(donor, version, false);
            Files.writeString(root.resolve("business-before.txt"), business.toString());
            evidence.setProperty("stage", "UPGRADE"); save();
            int applied = flyway(destination, 47).migrate().migrationsExecuted;
            assertEquals(47 - version, applied); flyway(destination, 47).validate();
            assertEquals(business, businessSnapshot(destination, version, true), "Historical actors, documents, finance, tasks, settings and complaints changed");
            verifyFinal(destination, version);
            String upgraded = completeSnapshot(destination);
            Files.writeString(root.resolve("copy-after.txt"), upgraded);
            assertEquals(0, flyway(destination, 47).migrate().migrationsExecuted);
            assertEquals(upgraded, completeSnapshot(destination));
            negativeControls(version, donor, destination);
            assertEquals(upgraded, completeSnapshot(destination), "Negative controls must preserve the valid upgrade copy");
            evidence.setProperty("migrationsExecuted", "" + applied);
            evidence.setProperty("copyAfterSha256", hash(upgraded.getBytes(StandardCharsets.UTF_8)));
            evidence.setProperty("flywayValidated", "true");
            evidence.setProperty("historicalBusinessPreserved", "true");
            evidence.setProperty("idempotent", "true");
            evidence.setProperty("result", "PASS");
        } catch (Throwable failure) {
            evidence.setProperty("result", "FAIL");
            evidence.setProperty("failure", failure.toString());
            throw failure;
        } finally {
            if (donorBefore != null) {
                String after = completeSnapshot(donor);
                evidence.setProperty("sourceAfterSha256", hash(after.getBytes(StandardCharsets.UTF_8)));
                evidence.setProperty("sourceUnchanged", "" + donorBefore.equals(after));
                assertEquals(donorBefore, after, "Historical source database was modified by copy upgrade");
            }
            evidence.setProperty("completedAtUtc", Instant.now().toString()); save();
            try {
                archiveAndRemove(destination, "destination-after", true);
                archiveAndRemove(database(version, "negative"), "negative-control", true);
                archiveAndRemove(donor, "source", false);
                evidence.setProperty("ownedDatabaseCleanup", "PASS");
            } catch (Throwable cleanup) {
                evidence.setProperty("result", "FAIL");
                evidence.setProperty("cleanupFailure", cleanup.toString());
                throw cleanup;
            } finally { save(); }
        }
    }
}

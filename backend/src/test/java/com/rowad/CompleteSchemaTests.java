package com.rowad;

import com.rowad.testing.DisposableDatabaseGuard;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class CompleteSchemaTests {
    @DynamicPropertySource
    static void refuseNonDisposableDatabaseBeforeContextStarts(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    @Autowired private JdbcTemplate runtime;
    @Autowired private DataSource runtimeDataSource;

    @Test
    void freshSeedMatchesPermissionCatalogAndRoleMatrix() {
        String[] keys = {
                "orders.create", "orders.read.own", "orders.read.all", "orders.update.own",
                "orders.delete.own", "invoices.issue.own", "invoices.issue.all",
                "documents.print.own", "documents.print.all", "payments.confirm", "refunds.confirm",
                "tasks.create", "tasks.read.own", "tasks.read.all", "tasks.update.own",
                "tasks.delete.own", "tasks.start", "tasks.complete.assigned", "tasks.fail.assigned",
                "reports.read", "reports.export", "users.manage", "roles.manage", "catalog.manage",
                "settings.manage", "operations.read", "complaints.read", "orders.review",
                "audit.read"
        };
        String[] labels = {
                "إنشاء الطلبات", "عرض طلباتي", "عرض جميع الطلبات", "تعديل طلباتي المؤهلة",
                "حذف طلباتي المؤهلة", "إصدار فواتير طلباتي", "إصدار فواتير جميع الطلبات",
                "طباعة مستندات طلباتي", "طباعة مستندات جميع الطلبات", "تأكيد السداد",
                "تأكيد الاسترداد", "إنشاء المهام", "عرض مهامي", "عرض جميع المهام",
                "تعديل مهامي الجديدة", "حذف مهامي الجديدة", "بدء تنفيذ المهام",
                "إكمال المهام المسندة إلي", "تسجيل فشل المهام المسندة إلي", "عرض التقارير",
                "تصدير التقارير", "إدارة المستخدمين", "إدارة الأدوار والصلاحيات",
                "إدارة المنتجات والخدمات", "إدارة إعدادات الشركة", "عرض حالة التشغيل والنسخ الاحتياطي",
                "عرض الشكاوى", "مراجعة أسعار الطلبات اليدوية", "عرض سجل الإجراءات"
        };
        List<Map<String, Object>> actual = runtime.queryForList(
                "SELECT permission_key, name_ar, description_ar, protected_scope FROM permission ORDER BY id");
        assertEquals(29, actual.size());
        for (int i = 0; i < keys.length; i++) {
            assertEquals(keys[i], actual.get(i).get("permission_key"));
            assertEquals(labels[i], actual.get(i).get("name_ar"));
            assertEquals("orders.review".equals(keys[i])
                    ? "قبول السعر اليدوي أو إحالته لمزيد من التحقيق"
                    : "complaints.read".equals(keys[i])
                    ? "عرض الشكاوى ومرفقاتها المقدمة لمدير النظام"
                    : "audit.read".equals(keys[i]) ? "عرض إجراءات المستخدمين ونتائجها" : labels[i],
                    actual.get(i).get("description_ar"));
            assertEquals(Set.of("refunds.confirm", "users.manage", "roles.manage",
                    "orders.review", "complaints.read", "audit.read").contains(keys[i]),
                    actual.get(i).get("protected_scope"));
        }
        assertEquals(List.of("CASHIER|أمين الصندوق|false", "EMPLOYEE|موظف|false",
                "SYSTEM_MANAGER|مدير|true", "TECHNICIAN|فني طباعة|false"), runtime.queryForList(
                "SELECT code || '|' || name_ar || '|' || protected FROM app_role ORDER BY code", String.class));
        assertEquals(39, runtime.queryForObject("SELECT count(*) FROM role_permission", Integer.class));
        assertEquals(Set.of("orders.create", "orders.read.own", "orders.update.own",
                "orders.delete.own", "invoices.issue.own", "documents.print.own", "tasks.create",
                "tasks.read.own", "tasks.update.own", "tasks.delete.own"), grantsFor("EMPLOYEE"));
        assertEquals(Set.of("orders.create", "orders.read.all", "orders.update.own",
                "orders.delete.own", "invoices.issue.all", "documents.print.all", "payments.confirm",
                "tasks.create", "tasks.read.all", "tasks.update.own", "tasks.delete.own"), grantsFor("CASHIER"));
        assertEquals(Set.of("orders.read.all", "documents.print.all", "refunds.confirm",
                "tasks.read.all", "reports.read", "reports.export", "users.manage", "roles.manage",
                "catalog.manage", "settings.manage", "operations.read", "orders.review",
                "complaints.read", "audit.read"), grantsFor("SYSTEM_MANAGER"));
        assertEquals(Set.of("tasks.read.all", "tasks.start", "tasks.complete.assigned",
                "tasks.fail.assigned"), grantsFor("TECHNICIAN"));
        assertEquals(0, runtime.queryForObject("SELECT count(*) FROM app_user", Integer.class));
        assertEquals(0, runtime.queryForObject(
                "SELECT count(*) FROM role_permission rp JOIN app_role r ON r.id = rp.role_id "
                        + "WHERE r.code = 'TECHNICIAN' AND rp.permission_key NOT LIKE 'tasks.%'", Integer.class));
        assertEquals(2, runtime.queryForObject(
                "SELECT count(*) FROM role_permission rp JOIN app_role r ON r.id = rp.role_id "
                        + "WHERE r.code = 'SYSTEM_MANAGER' AND rp.permission_key LIKE 'reports.%'", Integer.class));
        assertEquals(0, runtime.queryForObject(
                "SELECT count(*) FROM role_permission rp JOIN app_role r ON r.id = rp.role_id "
                        + "WHERE r.code <> 'SYSTEM_MANAGER' AND rp.permission_key LIKE 'reports.%'", Integer.class));
        assertEquals(0, runtime.queryForObject(
                "SELECT count(*) FROM role_permission rp JOIN app_role r ON r.id = rp.role_id "
                        + "WHERE r.code = 'SYSTEM_MANAGER' AND rp.permission_key IN "
                        + "('orders.create','payments.confirm','tasks.start')", Integer.class));
    }

    private Set<String> grantsFor(String roleCode) {
        return Set.copyOf(runtime.queryForList("SELECT rp.permission_key FROM role_permission rp "
                        + "JOIN app_role r ON r.id=rp.role_id WHERE r.code=?", String.class, roleCode));
    }

    @Test
    void starterCatalogAndPriorCompanyOptionSeedsAreExactAndUnpriced() {
        String[] items = {
                "طباعة بنر|متر مربع", "واجهات كلادينج|متر مربع", "حروف بارزة مضيئة|قطعة",
                "طباعة استيكرات|متر مربع", "تركيب استيكر سيارات|خدمة", "تصنيع ستاندات|قطعة",
                "طباعة أعلام|قطعة", "مطبوعات ورقية|قطعة", "لوحات إرشادية|قطعة",
                "طباعة تيشيرتات وملبوسات|قطعة", "تصنيع دروع أكريليك|قطعة", "طباعة أختام|قطعة",
                "قواعد مكتب|قطعة", "دروع كريستال|قطعة", "تصميم هوية بصرية|خدمة",
                "طباعة منتجات دعائية|قطعة", "طباعة فلكس|متر مربع",
                "طباعة استيكر شفاف|متر مربع", "طباعة استيكر أرضيات|متر مربع",
                "طباعة كانفاس|متر مربع", "طباعة مباشرة على أكريليك|متر مربع",
                "طباعة مباشرة على فوركس|متر مربع", "طباعة بوسترات|قطعة", "رول أب|قطعة",
                "قص استيكر|متر مربع", "قص وحفر ليزر|خدمة", "تصميم جرافيك|خدمة",
                "تغليف مطبوعات بطبقة حماية|متر مربع", "تركيب لوحات|خدمة",
                "تركيب مطبوعات على الجدران|متر مربع"
        };
        List<String> actual = runtime.queryForList(
                "SELECT name_ar || '|' || unit FROM catalog_item "
                + "WHERE source_code IS NULL ORDER BY id", String.class);
        assertEquals(Arrays.asList(items), actual);
        assertEquals(0, runtime.queryForObject(
                "SELECT count(*) FROM catalog_item WHERE source_code IS NULL "
                + "AND (active OR gross_price IS NOT NULL)", Integer.class));
        assertEquals(7, runtime.queryForObject("SELECT count(*) FROM application_option", Integer.class));
        assertEquals(Set.of("CLEAR_ACRYLIC|تطبيق على أكريليك شفاف",
                "METAL_BOARD|تطبيق على لوح معدني", "CUSTOMER_WALL|تطبيق على جدار في موقع العميل",
                "VINYL_BOARD|تطبيق على لوح فينيل", "FOREX|تطبيق على فوركس",
                "WHITE_ACRYLIC|تطبيق على أكريليك أبيض", "BLACK_ACRYLIC|تطبيق على أكريليك أسود"),
                Set.copyOf(runtime.queryForList(
                        "SELECT code || '|' || name_ar FROM application_option", String.class)));
        assertEquals("الرياض, صاحية اللبن, شارع حائل, ١٣٧٦٢", runtime.queryForObject(
                "SELECT address FROM company_settings WHERE id=1", String.class));
    }

    @Test
    void requiredIndexesAndRuntimeRestrictionsExistAndPlannerCanUseThem() throws Exception {
        Set<String> names = Set.copyOf(runtime.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname=current_schema()", String.class));
        for (String name : List.of("sales_order_created_at_idx", "sales_order_creator_created_idx",
                "sales_order_status_created_idx", "sales_order_mobile_idx",
                "order_line_catalog_order_idx", "order_payment_paid_at_actor_idx",
                "order_payment_actor_paid_idx", "order_refund_refunded_at_actor_idx",
                "order_refund_actor_refunded_idx", "production_task_state_created_idx",
                "production_task_creator_created_idx", "production_task_assignee_state_idx",
                "production_task_ended_at_idx", "production_task_state_ended_idx",
                "domain_event_created_at_idx", "document_job_due_idx", "report_job_due_idx")) {
            assertTrue(names.contains(name), "Missing index " + name);
        }
        assertFalse(Boolean.TRUE.equals(runtime.queryForObject(
                "SELECT has_table_privilege(current_user,'permission','INSERT')", Boolean.class)));
        assertFalse(Boolean.TRUE.equals(runtime.queryForObject(
                "SELECT has_schema_privilege(current_user,current_schema(),'CREATE')", Boolean.class)));
        try (Connection connection = runtimeDataSource.getConnection(); Statement sql = connection.createStatement()) {
            connection.setAutoCommit(false);
            sql.execute("SET LOCAL enable_seqscan = off");
            String taskPlan = explain(sql, "SELECT id FROM production_task WHERE status='CREATED' "
                    + "ORDER BY created_at, id LIMIT 10");
            assertTrue(taskPlan.contains("production_task_state_created_idx"), taskPlan);
            String paymentPlan = explain(sql, "SELECT id FROM order_payment WHERE confirmed_by='"
                    + UUID.randomUUID() + "' ORDER BY paid_at DESC, id LIMIT 10");
            assertTrue(paymentPlan.contains("order_payment_actor_paid_idx"), paymentPlan);
            connection.rollback();
        }
    }

    private static String explain(Statement sql, String query) throws Exception {
        try (ResultSet rows = sql.executeQuery("EXPLAIN (COSTS OFF) " + query)) {
            StringBuilder plan = new StringBuilder();
            while (rows.next()) plan.append(rows.getString(1)).append('\n');
            return plan.toString();
        }
    }

    @Test
    void representativeVersionNineUpgradePreservesOperationalChanges() throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        String schema = "rowad_upgrade_fixture_" + UUID.randomUUID().toString().replace("-", "");
        String url = System.getenv("ROWAD_DB_URL");
        String user = System.getenv("ROWAD_DB_MIGRATION_USER");
        String password = System.getenv("ROWAD_DB_MIGRATION_PASSWORD");
        try (Connection admin = DriverManager.getConnection(url, user, password);
             Statement sql = admin.createStatement()) {
            sql.execute("CREATE SCHEMA " + schema);
            try {
                Flyway oldVersion = Flyway.configure().dataSource(url, user, password)
                        .schemas(schema).defaultSchema(schema).locations("classpath:db/migration")
                        .target(MigrationVersion.fromVersion("9")).load();
                oldVersion.migrate();
                try (Connection fixture = DriverManager.getConnection(url, user, password);
                     Statement change = fixture.createStatement()) {
                    fixture.setSchema(schema);
                    change.executeUpdate("UPDATE company_settings SET address='عنوان تشغيل سابق' WHERE id=1");
                    change.executeUpdate("UPDATE application_option SET name_ar='خيار معدل' "
                            + "WHERE code='FOREX'");
                    change.executeUpdate("INSERT INTO app_role(id,code,name_ar) VALUES ('"
                            + UUID.randomUUID() + "','CUSTOM_FIXTURE','دور سابق')");
                    UUID priorUser = UUID.randomUUID();
                    change.executeUpdate("INSERT INTO app_user(id,username,normalized_username,"
                            + "display_name,password_hash) VALUES ('" + priorUser
                            + "','prior-manager','prior-manager','مستخدم سابق','test-only-hash')");
                }
                Flyway current = Flyway.configure().dataSource(url, user, password)
                        .schemas(schema).defaultSchema(schema).locations("classpath:db/migration").load();
                current.migrate();
                assertTrue(current.validateWithResult().validationSuccessful);
                try (Connection fixture = DriverManager.getConnection(url, user, password);
                     Statement read = fixture.createStatement()) {
                    fixture.setSchema(schema);
                    assertEquals("48", current.info().current().getVersion().getVersion());
                    assertEquals("عنوان تشغيل سابق", scalar(read,
                            "SELECT address FROM company_settings WHERE id=1"));
                    assertEquals("خيار معدل", scalar(read,
                            "SELECT name_ar FROM application_option WHERE code='FOREX'"));
                    assertEquals("5", scalar(read, "SELECT count(*) FROM app_role"));
                    assertEquals("29", scalar(read, "SELECT count(*) FROM permission"));
                    assertEquals("30", scalar(read, "SELECT count(*) FROM catalog_item "
                            + "WHERE source_code IS NULL"));
                    assertEquals("12", scalar(read, "SELECT count(*) FROM catalog_category "
                            + "WHERE code LIKE 'WORKBOOK_%'"));
                    assertEquals("f", scalar(read,
                            "SELECT consumed_at IS NULL FROM manager_bootstrap WHERE singleton_id=1"));
                }
            } finally {
                if (!schema.matches("rowad_upgrade_fixture_[0-9a-f]{32}")) {
                    throw new IllegalStateException("Unsafe upgrade fixture schema name");
                }
                sql.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    private static String scalar(Statement sql, String query) throws Exception {
        try (ResultSet row = sql.executeQuery(query)) {
            assertTrue(row.next());
            return row.getString(1);
        }
    }
}

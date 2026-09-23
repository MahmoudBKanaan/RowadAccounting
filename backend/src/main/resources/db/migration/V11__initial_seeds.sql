-- Instruction 03.09. Flyway V010 would collide with numeric V10.
-- The confirmed company values and seven task options were seeded in V2/V5.
-- Do not reinsert/update them here: operational changes must survive upgrades.
-- No initial user or password is stored in a migration.

INSERT INTO app_role (id, code, name_ar, description_ar, protected) VALUES
    ('00000000-0000-4000-8100-000000000001', 'EMPLOYEE', 'موظف', 'موظف', false),
    ('00000000-0000-4000-8100-000000000002', 'CASHIER', 'أمين الصندوق', 'أمين الصندوق', false),
    ('00000000-0000-4000-8100-000000000003', 'SYSTEM_MANAGER', 'مدير', 'مدير', true),
    ('00000000-0000-4000-8100-000000000004', 'TECHNICIAN', 'فني طباعة', 'فني طباعة', false);

INSERT INTO permission (id, permission_key, name_ar, description_ar, protected_scope) VALUES
    ('00000000-0000-4000-8200-000000000001', 'orders.create', 'إنشاء الطلبات', 'إنشاء الطلبات', false),
    ('00000000-0000-4000-8200-000000000002', 'orders.read.own', 'عرض طلباتي', 'عرض طلباتي', false),
    ('00000000-0000-4000-8200-000000000003', 'orders.read.all', 'عرض جميع الطلبات', 'عرض جميع الطلبات', false),
    ('00000000-0000-4000-8200-000000000004', 'orders.update.own', 'تعديل طلباتي المؤهلة', 'تعديل طلباتي المؤهلة', false),
    ('00000000-0000-4000-8200-000000000005', 'orders.delete.own', 'حذف طلباتي المؤهلة', 'حذف طلباتي المؤهلة', false),
    ('00000000-0000-4000-8200-000000000006', 'invoices.issue.own', 'إصدار فواتير طلباتي', 'إصدار فواتير طلباتي', false),
    ('00000000-0000-4000-8200-000000000007', 'invoices.issue.all', 'إصدار فواتير جميع الطلبات', 'إصدار فواتير جميع الطلبات', false),
    ('00000000-0000-4000-8200-000000000008', 'documents.print.own', 'طباعة مستندات طلباتي', 'طباعة مستندات طلباتي', false),
    ('00000000-0000-4000-8200-000000000009', 'documents.print.all', 'طباعة مستندات جميع الطلبات', 'طباعة مستندات جميع الطلبات', false),
    ('00000000-0000-4000-8200-000000000010', 'payments.confirm', 'تأكيد السداد', 'تأكيد السداد', false),
    ('00000000-0000-4000-8200-000000000011', 'refunds.confirm', 'تأكيد الاسترداد', 'تأكيد الاسترداد', true),
    ('00000000-0000-4000-8200-000000000012', 'tasks.create', 'إنشاء المهام', 'إنشاء المهام', false),
    ('00000000-0000-4000-8200-000000000013', 'tasks.read.own', 'عرض مهامي', 'عرض مهامي', false),
    ('00000000-0000-4000-8200-000000000014', 'tasks.read.all', 'عرض جميع المهام', 'عرض جميع المهام', false),
    ('00000000-0000-4000-8200-000000000015', 'tasks.update.own', 'تعديل مهامي الجديدة', 'تعديل مهامي الجديدة', false),
    ('00000000-0000-4000-8200-000000000016', 'tasks.delete.own', 'حذف مهامي الجديدة', 'حذف مهامي الجديدة', false),
    ('00000000-0000-4000-8200-000000000017', 'tasks.start', 'بدء تنفيذ المهام', 'بدء تنفيذ المهام', false),
    ('00000000-0000-4000-8200-000000000018', 'tasks.complete.assigned', 'إكمال المهام المسندة إلي', 'إكمال المهام المسندة إلي', false),
    ('00000000-0000-4000-8200-000000000019', 'tasks.fail.assigned', 'تسجيل فشل المهام المسندة إلي', 'تسجيل فشل المهام المسندة إلي', false),
    ('00000000-0000-4000-8200-000000000020', 'reports.read', 'عرض التقارير', 'عرض التقارير', false),
    ('00000000-0000-4000-8200-000000000021', 'reports.export', 'تصدير التقارير', 'تصدير التقارير', false),
    ('00000000-0000-4000-8200-000000000022', 'users.manage', 'إدارة المستخدمين', 'إدارة المستخدمين', true),
    ('00000000-0000-4000-8200-000000000023', 'roles.manage', 'إدارة الأدوار والصلاحيات', 'إدارة الأدوار والصلاحيات', true),
    ('00000000-0000-4000-8200-000000000024', 'catalog.manage', 'إدارة المنتجات والخدمات', 'إدارة المنتجات والخدمات', false),
    ('00000000-0000-4000-8200-000000000025', 'settings.manage', 'إدارة إعدادات الشركة', 'إدارة إعدادات الشركة', false),
    ('00000000-0000-4000-8200-000000000026', 'operations.read', 'عرض حالة التشغيل والنسخ الاحتياطي', 'عرض حالة التشغيل والنسخ الاحتياطي', false);

-- Exact KB 5.1 default matrix; cashier grants are explicit, not inherited.
-- This seeds manager report grants, but does not decide whether non-manager
-- custom roles may delegate them. Report routes remain blocked under 00.02.
WITH grants(role_code, permission_key) AS (VALUES
    ('EMPLOYEE','orders.create'), ('EMPLOYEE','orders.read.own'),
    ('EMPLOYEE','orders.update.own'), ('EMPLOYEE','orders.delete.own'),
    ('EMPLOYEE','invoices.issue.own'), ('EMPLOYEE','documents.print.own'),
    ('EMPLOYEE','tasks.create'), ('EMPLOYEE','tasks.read.own'),
    ('EMPLOYEE','tasks.update.own'), ('EMPLOYEE','tasks.delete.own'),
    ('CASHIER','orders.create'), ('CASHIER','orders.read.all'),
    ('CASHIER','orders.update.own'), ('CASHIER','orders.delete.own'),
    ('CASHIER','invoices.issue.all'), ('CASHIER','documents.print.all'),
    ('CASHIER','payments.confirm'), ('CASHIER','tasks.create'),
    ('CASHIER','tasks.read.all'), ('CASHIER','tasks.update.own'),
    ('CASHIER','tasks.delete.own'),
    ('SYSTEM_MANAGER','orders.read.all'), ('SYSTEM_MANAGER','documents.print.all'),
    ('SYSTEM_MANAGER','refunds.confirm'), ('SYSTEM_MANAGER','tasks.read.all'),
    ('SYSTEM_MANAGER','reports.read'), ('SYSTEM_MANAGER','reports.export'),
    ('SYSTEM_MANAGER','users.manage'), ('SYSTEM_MANAGER','roles.manage'),
    ('SYSTEM_MANAGER','catalog.manage'), ('SYSTEM_MANAGER','settings.manage'),
    ('SYSTEM_MANAGER','operations.read'),
    ('TECHNICIAN','tasks.read.all'), ('TECHNICIAN','tasks.start'),
    ('TECHNICIAN','tasks.complete.assigned'), ('TECHNICIAN','tasks.fail.assigned')
), numbered AS (
    SELECT role_code, permission_key,
           row_number() OVER (ORDER BY role_code, permission_key) AS ordinal
    FROM grants
)
INSERT INTO role_permission (id, role_id, permission_key)
SELECT ('00000000-0000-4000-8300-' || lpad(n.ordinal::text, 12, '0'))::uuid,
       r.id, n.permission_key
FROM numbered n JOIN app_role r ON r.code = n.role_code;

-- KB 23 names and units are exact. Category/kind mappings below are the
-- provisional I013 implementation defaults, editable before activation.
-- All items stay inactive and unpriced; IDs P001-P030 are stable seed aliases.
WITH starter(alias, name_ar, unit, category_code, kind) AS (VALUES
    ('P001','طباعة بنر','متر مربع','PRINTING','PRODUCT'),
    ('P002','واجهات كلادينج','متر مربع','SIGNAGE','PRODUCT'),
    ('P003','حروف بارزة مضيئة','قطعة','SIGNAGE','PRODUCT'),
    ('P004','طباعة استيكرات','متر مربع','PRINTING','PRODUCT'),
    ('P005','تركيب استيكر سيارات','خدمة','INSTALLATION','SERVICE'),
    ('P006','تصنيع ستاندات','قطعة','FABRICATION','PRODUCT'),
    ('P007','طباعة أعلام','قطعة','PROMOTIONAL','PRODUCT'),
    ('P008','مطبوعات ورقية','قطعة','PRINTING','PRODUCT'),
    ('P009','لوحات إرشادية','قطعة','SIGNAGE','PRODUCT'),
    ('P010','طباعة تيشيرتات وملبوسات','قطعة','PROMOTIONAL','PRODUCT'),
    ('P011','تصنيع دروع أكريليك','قطعة','FABRICATION','PRODUCT'),
    ('P012','طباعة أختام','قطعة','FABRICATION','PRODUCT'),
    ('P013','قواعد مكتب','قطعة','PROMOTIONAL','PRODUCT'),
    ('P014','دروع كريستال','قطعة','PROMOTIONAL','PRODUCT'),
    ('P015','تصميم هوية بصرية','خدمة','DESIGN','SERVICE'),
    ('P016','طباعة منتجات دعائية','قطعة','PROMOTIONAL','PRODUCT'),
    ('P017','طباعة فلكس','متر مربع','PRINTING','PRODUCT'),
    ('P018','طباعة استيكر شفاف','متر مربع','PRINTING','PRODUCT'),
    ('P019','طباعة استيكر أرضيات','متر مربع','PRINTING','PRODUCT'),
    ('P020','طباعة كانفاس','متر مربع','PRINTING','PRODUCT'),
    ('P021','طباعة مباشرة على أكريليك','متر مربع','PRINTING','PRODUCT'),
    ('P022','طباعة مباشرة على فوركس','متر مربع','PRINTING','PRODUCT'),
    ('P023','طباعة بوسترات','قطعة','PRINTING','PRODUCT'),
    ('P024','رول أب','قطعة','SIGNAGE','PRODUCT'),
    ('P025','قص استيكر','متر مربع','FABRICATION','SERVICE'),
    ('P026','قص وحفر ليزر','خدمة','FABRICATION','SERVICE'),
    ('P027','تصميم جرافيك','خدمة','DESIGN','SERVICE'),
    ('P028','تغليف مطبوعات بطبقة حماية','متر مربع','PRINTING','SERVICE'),
    ('P029','تركيب لوحات','خدمة','INSTALLATION','SERVICE'),
    ('P030','تركيب مطبوعات على الجدران','متر مربع','INSTALLATION','SERVICE')
)
INSERT INTO catalog_item (id, name_ar, category_id, kind, unit, gross_price, active)
SELECT ('00000000-0000-4000-8400-' || lpad(substring(s.alias FROM 2), 12, '0'))::uuid,
       s.name_ar, c.id, s.kind, s.unit, NULL, false
FROM starter s JOIN catalog_category c ON c.code = s.category_code;

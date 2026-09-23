-- Exact disposable rowad_load_2204 database only. Never run against rowad or rowad_dev.
\set ON_ERROR_STOP on
DO $$ BEGIN
  IF current_database() <> 'rowad_load_2204' THEN
    RAISE EXCEPTION 'Refusing a non-disposable load database';
  END IF;
END $$;
BEGIN;
DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM app_user WHERE username LIKE 'load22_%') OR
     EXISTS (SELECT 1 FROM sales_order WHERE customer_name LIKE 'عميل حمل 22.04 %') OR
     EXISTS (SELECT 1 FROM production_task WHERE title LIKE 'مهمة حمل 22.04 %') THEN
    RAISE EXCEPTION '22.04 load data already exists; refusing duplicate seed';
  END IF;
  IF (SELECT count(*) FROM app_role WHERE code IN
      ('SYSTEM_MANAGER','EMPLOYEE','CASHIER','TECHNICIAN')) <> 4 THEN
    RAISE EXCEPTION 'Role migrations are incomplete';
  END IF;
END $$;

WITH actors(username,role_code) AS (VALUES
 ('load22_manager','SYSTEM_MANAGER'),
 ('load22_employee_1','EMPLOYEE'),('load22_employee_2','EMPLOYEE'),
 ('load22_employee_3','EMPLOYEE'),
 ('load22_cashier_1','CASHIER'),('load22_cashier_2','CASHIER'),
 ('load22_technician_1','TECHNICIAN'),('load22_technician_2','TECHNICIAN'),
 ('load22_technician_3','TECHNICIAN'),('load22_technician_4','TECHNICIAN'))
INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password)
SELECT md5('rowad-22-04-' || username)::uuid,username,username,
       'مستخدم حمل ' || username,
       '$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC',false
FROM actors;
WITH actors(username,role_code) AS (VALUES
 ('load22_manager','SYSTEM_MANAGER'),
 ('load22_employee_1','EMPLOYEE'),('load22_employee_2','EMPLOYEE'),
 ('load22_employee_3','EMPLOYEE'),
 ('load22_cashier_1','CASHIER'),('load22_cashier_2','CASHIER'),
 ('load22_technician_1','TECHNICIAN'),('load22_technician_2','TECHNICIAN'),
 ('load22_technician_3','TECHNICIAN'),('load22_technician_4','TECHNICIAN'))
INSERT INTO user_role(id,user_id,role_id)
SELECT gen_random_uuid(),u.id,r.id FROM actors a
JOIN app_user u ON u.username=a.username JOIN app_role r ON r.code=a.role_code;

INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active)
VALUES ('00000000-0000-4000-8800-000000000001','صنف حمل تجريبي',
        '00000000-0000-4000-8000-000000000001','PRODUCT','قطعة',115.00,true);

CREATE TEMP TABLE load_order_ids AS
SELECT n,md5('rowad-load-22-04-order-' || n)::uuid AS id,
       nextval('order_number_seq') AS number_value,
       now() - ((36500-n) * interval '30 minutes') AS created_at,
       CASE WHEN n % 4 = 0 THEN 2 ELSE 1 END AS line_count
FROM generate_series(1,36500) AS n;
INSERT INTO sales_order(id,number_value,created_by,customer_name,customer_phone,
    status,pricing_mode,discount_pct,total_before_discount,discount_amount,
    net_amount,vat_amount,gross_total,created_at,updated_at)
SELECT id,number_value,
       md5('rowad-22-04-load22_employee_' || (n % 3 + 1))::uuid,
       'عميل حمل 22.04 ' || n,
       '05' || lpad((n % 100000000)::text,8,'0'),
       'PENDING_PAYMENT','CATALOG',0,
       115.00*line_count,0,100.00*line_count,15.00*line_count,
       115.00*line_count,created_at,created_at
FROM load_order_ids;
INSERT INTO order_line(id,order_id,position,catalog_item_id,category_id,
    category_code_snapshot,category_name_snapshot,kind_snapshot,name_snapshot,
    unit_snapshot,catalog_price_gross_snapshot,applied_unit_price_gross,quantity,
    vat_rate_pct,gross_before_discount,discount_amount,net_amount,vat_amount,
    gross_after_discount)
SELECT md5('rowad-load-22-04-line-' || o.n || '-' || line.position)::uuid,
       o.id,line.position,'00000000-0000-4000-8800-000000000001',
       '00000000-0000-4000-8000-000000000001',
       'PRINTING','الطباعة','PRODUCT','صنف حمل تجريبي','قطعة',115.00,115.00,
       1.000,15,115.00,0,100.00,15.00,115.00
FROM load_order_ids o
CROSS JOIN LATERAL generate_series(1,o.line_count) AS line(position);

CREATE TEMP TABLE load_task_ids AS
SELECT n,md5('rowad-load-22-04-task-' || n)::uuid AS id,
       nextval('task_number_seq') AS number_value,
       now() - ((18250-n+48) * interval '1 hour') AS created_at
FROM generate_series(1,18250) AS n;
INSERT INTO production_task(id,number_value,created_by,title,description,conditions,
    status,assigned_technician_id,started_at,ended_at,failure_reason,created_at,updated_at)
SELECT id,number_value,
       md5('rowad-22-04-load22_employee_' || (n % 3 + 1))::uuid,
       'مهمة حمل 22.04 ' || n,'وصف مهمة اختبار الحمل','شروط تجريبية',
       'CREATED',NULL,NULL,NULL,NULL,created_at,created_at
FROM load_task_ids;
INSERT INTO file_object(id,storage_key,original_name,byte_size,mime_classification,
    sha256,uploader_id,created_at,verified_at)
SELECT md5('rowad-load-22-04-file-' || l.n)::uuid,
       md5('rowad-load-22-04-storage-' || l.n)::uuid,
       'load-design-' || l.n || '.pdf',
       octet_length(convert_to('%PDF-1.4' || chr(10) ||
           'Rowad load design ' || l.n || chr(10) || '%%EOF' || chr(10),'UTF8')),
       'application/pdf',
       encode(sha256(convert_to('%PDF-1.4' || chr(10) ||
           'Rowad load design ' || l.n || chr(10) || '%%EOF' || chr(10),'UTF8')),'hex'),
       md5('rowad-22-04-load22_employee_' || (l.n % 3 + 1))::uuid,
       l.created_at,l.created_at
FROM load_task_ids l;
INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position,attached_at)
SELECT l.id,md5('rowad-load-22-04-file-' || l.n)::uuid,
       md5('rowad-22-04-load22_employee_' || (l.n % 3 + 1))::uuid,
       'DESIGN',1,l.created_at
FROM load_task_ids l;
INSERT INTO task_application_option(task_id,option_code,label_snapshot)
SELECT id,'CLEAR_ACRYLIC','تطبيق على أكريليك شفاف'
FROM load_task_ids WHERE n % 3 = 0;
UPDATE production_task t SET status='IN_PROGRESS',
    assigned_technician_id=md5('rowad-22-04-load22_technician_' || (l.n % 4 + 1))::uuid,
    started_at=t.created_at + interval '1 hour',
    updated_at=t.created_at + interval '1 hour'
FROM load_task_ids l WHERE t.id=l.id AND l.n % 4 <> 0;
UPDATE production_task t SET
    status=CASE WHEN l.n % 4 = 2 THEN 'COMPLETED' ELSE 'FAILED' END,
    ended_at=t.created_at + interval '2 hours',
    failure_reason=CASE WHEN l.n % 4 = 3 THEN 'تعذر التنفيذ في تجربة الحمل' ELSE NULL END,
    updated_at=t.created_at + interval '2 hours'
FROM load_task_ids l WHERE t.id=l.id AND l.n % 4 IN (2,3);
COMMIT;
ANALYZE sales_order;
ANALYZE order_line;
ANALYZE production_task;
ANALYZE task_application_option;
SELECT (SELECT count(*) FROM sales_order) AS orders,
       (SELECT count(*) FROM order_line) AS order_lines,
       (SELECT count(*) FROM production_task) AS tasks,
       (SELECT count(*) FROM app_user WHERE username LIKE 'load22_%') AS load_users;

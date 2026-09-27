\set ON_ERROR_STOP on
-- Current development installation only. This fixture never writes catalogue tables.
BEGIN;
DO $$
BEGIN
  IF current_database() <> 'rowad_dev' THEN
    RAISE EXCEPTION 'Synthetic fixture is limited to rowad_dev';
  END IF;
  IF (SELECT count(*) FROM catalog_item WHERE active AND source_code IN ('AA01','AA34','AA43','AA58')) <> 4 THEN
    RAISE EXCEPTION 'The expected existing workbook catalogue is unavailable';
  END IF;
  IF (SELECT count(*) FROM app_role WHERE code IN
      ('SYSTEM_MANAGER','EMPLOYEE','CASHIER','TECHNICIAN','DESIGNER')) <> 5 THEN
    RAISE EXCEPTION 'Role baseline is incomplete';
  END IF;
END $$;

INSERT INTO app_role(id,code,name_ar,description_ar,protected)
VALUES (md5('rowad-syn26-auditor-role')::uuid,'SYNTHETIC_AUDITOR',
  'مدقق بيانات اصطناعية','دور قراءة تجريبي لا يمنح عضوية المدير المحمية',false)
ON CONFLICT (code) DO NOTHING;

WITH actors(username,display_name,role_code) AS (VALUES
  ('syn26_manager','مدير بيانات اصطناعية','SYSTEM_MANAGER'),
  ('syn26_sales_a','موظف مبيعات اصطناعي أ','EMPLOYEE'),
  ('syn26_sales_b','موظف مبيعات اصطناعي ب','EMPLOYEE'),
  ('syn26_cashier','أمين صندوق اصطناعي','CASHIER'),
  ('syn26_tech_a','فني اصطناعي أ','TECHNICIAN'),
  ('syn26_tech_b','فني اصطناعي ب','TECHNICIAN'),
  ('syn26_designer','مصمم بيانات اصطناعية','DESIGNER'),
  ('syn26_auditor','مدقق بيانات اصطناعية','SYNTHETIC_AUDITOR'))
INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,
                     must_change_password)
SELECT md5('rowad-syn26-user-' || username)::uuid,username,username,display_name,
       '$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC',false
FROM actors
ON CONFLICT (normalized_username) DO NOTHING;

WITH actors(username,role_code) AS (VALUES
  ('syn26_manager','SYSTEM_MANAGER'),('syn26_sales_a','EMPLOYEE'),
  ('syn26_sales_b','EMPLOYEE'),('syn26_cashier','CASHIER'),
  ('syn26_tech_a','TECHNICIAN'),('syn26_tech_b','TECHNICIAN'),
  ('syn26_designer','DESIGNER'),('syn26_auditor','SYNTHETIC_AUDITOR'))
INSERT INTO user_role(id,user_id,role_id)
SELECT md5('rowad-syn26-user-role-' || a.username || '-' || a.role_code)::uuid,
       u.id,r.id
FROM actors a JOIN app_user u ON u.normalized_username=a.username
JOIN app_role r ON r.code=a.role_code
ON CONFLICT (user_id,role_id) DO NOTHING;

WITH grants(permission_key) AS (VALUES ('orders.read.all'),('tasks.read.all'),
  ('documents.print.all'),('reports.read'))
INSERT INTO role_permission(id,role_id,permission_key)
SELECT md5('rowad-syn26-auditor-' || g.permission_key)::uuid,r.id,g.permission_key
FROM grants g CROSS JOIN app_role r WHERE r.code='SYNTHETIC_AUDITOR'
ON CONFLICT (role_id,permission_key) DO NOTHING;

-- Twenty-four dated, priced orders exercise creator, customer/company, item,
-- discount and date-filter paths. Later stages add issued/paid/refunded states.
WITH missing AS (
  SELECT n,md5('rowad-syn26-order-' || n)::uuid AS id,
         CASE WHEN n % 2 = 0 THEN 'syn26_sales_b' ELSE 'syn26_sales_a' END AS creator,
         CASE WHEN n % 2 = 0 THEN 'AA58' ELSE 'AA43' END AS source_code,
         CASE WHEN n % 8 = 0 THEN 20 WHEN n % 4 = 0 THEN 10
              WHEN n % 3 = 0 THEN 5 ELSE 0 END AS discount_pct,
         (1 + n % 3)::integer AS item_count,
         now() - ((25 - n) * interval '4 days') AS created_at
  FROM generate_series(1,24) AS n
  WHERE NOT EXISTS (SELECT 1 FROM sales_order o
                    WHERE o.id=md5('rowad-syn26-order-' || n)::uuid)
), priced AS (
  SELECT m.*,u.id AS creator_id,i.id AS item_id,i.category_id,i.version AS item_version,
         i.name_ar,i.kind,i.unit,i.gross_price,c.code AS category_code,
         c.name_ar AS category_name,
         (i.gross_price * m.item_count)::numeric(16,2) AS before_amount
  FROM missing m JOIN app_user u ON u.normalized_username=m.creator
  JOIN catalog_item i ON i.source_code=m.source_code
  JOIN catalog_category c ON c.id=i.category_id
), amounts AS (
  SELECT p.*,
         round(p.before_amount * p.discount_pct / 100.0,2) AS discount_amount,
         p.before_amount - round(p.before_amount * p.discount_pct / 100.0,2) AS gross_amount
  FROM priced p
), final_rows AS (
  SELECT a.*,round(a.gross_amount / 1.15,2) AS net_amount,
         a.gross_amount - round(a.gross_amount / 1.15,2) AS vat_amount,
         nextval('order_number_seq') AS number_value
  FROM amounts a
)
INSERT INTO sales_order(id,number_value,created_by,customer_name,customer_phone,
  buyer_vat_number,buyer_address,status,pricing_mode,discount_pct,
  total_before_discount,discount_amount,net_amount,vat_amount,gross_total,
  created_at,updated_at,billing_type,buyer_id_type,buyer_street,
  buyer_building_number,buyer_district,buyer_city,buyer_postal_code,buyer_country_code)
SELECT id,number_value,creator_id,
       'بيانات اصطناعية — عميل ' || lpad(n::text,2,'0'),
       '0598' || lpad(n::text,6,'0'),
       CASE WHEN n % 6 = 0 THEN '300000000000003' ELSE NULL END,
       CASE WHEN n % 6 = 0 THEN 'الرياض، حي الاختبار، شارع البيانات' ELSE NULL END,
       'PENDING_PAYMENT','CATALOG',discount_pct,
       before_amount,discount_amount,net_amount,vat_amount,gross_amount,
       created_at,created_at,
       CASE WHEN n % 6 = 0 THEN 'COMPANY' ELSE 'CUSTOMER' END,
       CASE WHEN n % 6 = 0 THEN 'VAT' ELSE NULL END,
       CASE WHEN n % 6 = 0 THEN 'شارع البيانات' ELSE NULL END,
       CASE WHEN n % 6 = 0 THEN '1234' ELSE NULL END,
       CASE WHEN n % 6 = 0 THEN 'حي الاختبار' ELSE NULL END,
       CASE WHEN n % 6 = 0 THEN 'الرياض' ELSE NULL END,
       CASE WHEN n % 6 = 0 THEN '12345' ELSE NULL END,
       CASE WHEN n % 6 = 0 THEN 'SA' ELSE NULL END
FROM final_rows;

WITH rows AS (
  SELECT n,o.id AS order_id,i.id AS item_id,i.version AS item_version,
         i.category_id,c.code AS category_code,c.name_ar AS category_name,
         i.kind,i.name_ar,i.unit,i.gross_price,
         (1 + n % 3)::integer AS item_count,
         CASE WHEN n % 8 = 0 THEN 20 WHEN n % 4 = 0 THEN 10
              WHEN n % 3 = 0 THEN 5 ELSE 0 END AS line_discount_pct,
         o.total_before_discount,o.discount_amount,o.net_amount,o.vat_amount,o.gross_total
  FROM generate_series(1,24) AS n
  JOIN sales_order o ON o.id=md5('rowad-syn26-order-' || n)::uuid
  JOIN catalog_item i ON i.source_code=CASE WHEN n % 2 = 0 THEN 'AA58' ELSE 'AA43' END
  JOIN catalog_category c ON c.id=i.category_id
  WHERE NOT EXISTS (SELECT 1 FROM order_line l WHERE l.order_id=o.id)
)
INSERT INTO order_line(id,order_id,position,catalog_item_id,category_id,
  category_code_snapshot,category_name_snapshot,kind_snapshot,name_snapshot,
  unit_snapshot,catalog_price_gross_snapshot,applied_unit_price_gross,
  quantity,note,vat_rate_pct,gross_before_discount,discount_amount,
  net_amount,vat_amount,gross_after_discount,catalog_version_snapshot,
  item_count,line_discount_pct)
SELECT md5('rowad-syn26-line-' || n)::uuid,order_id,1,item_id,category_id,
       category_code,category_name,kind,name_ar,unit,gross_price,gross_price,
       item_count::numeric(12,3),'بند اصطناعي لاختبار الأسعار والحالة',15,
       total_before_discount,discount_amount,net_amount,vat_amount,gross_total,
       item_version,item_count,line_discount_pct
FROM rows;

COMMIT;
SELECT count(*) AS synthetic_orders FROM sales_order
WHERE customer_name LIKE 'بيانات اصطناعية — عميل %';

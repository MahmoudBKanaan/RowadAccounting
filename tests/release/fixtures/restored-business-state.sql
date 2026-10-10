-- Current column names/types with relaxed constraints for corrupt-archive tests.
CREATE TABLE app_user(id uuid PRIMARY KEY,active boolean);
CREATE TABLE app_role(id uuid PRIMARY KEY,code text,protected boolean);
CREATE TABLE user_role(user_id uuid,role_id uuid);
CREATE TABLE role_permission(role_id uuid,permission_key text);
CREATE TABLE manager_bootstrap(singleton_id int,consumed_at timestamptz,manager_user_id uuid);
CREATE TABLE sales_order(id uuid PRIMARY KEY,status text,net_amount numeric(16,2),vat_amount numeric(16,2),gross_total numeric(16,2),created_by uuid,invoice_id uuid,
 manual_review_required boolean,review_status text,review_note text,reviewed_by uuid,reviewed_at timestamptz,version bigint,review_version bigint,pricing_mode text);
CREATE TABLE order_line(id uuid PRIMARY KEY,order_id uuid,position int,catalog_item_id uuid,name_snapshot text,net_amount numeric(16,2),vat_amount numeric(16,2),gross_after_discount numeric(16,2),manual_price_used boolean);
CREATE TABLE order_payment(id uuid PRIMARY KEY,order_id uuid,confirmed_by uuid,paid_at timestamptz,net_amount numeric(16,2),vat_amount numeric(16,2),gross_amount numeric(16,2));
CREATE TABLE order_refund(id uuid PRIMARY KEY,order_id uuid,payment_id uuid,net_amount numeric(16,2),vat_amount numeric(16,2),gross_amount numeric(16,2),refunded_at timestamptz);
CREATE TABLE invoice(id uuid PRIMARY KEY,order_id uuid,number text,number_value bigint,issued_by uuid,issued_at timestamptz,snapshot_json jsonb,snapshot_html text,template_version text,
 logo_asset_id uuid,logo_version int,pdf_bytes bytea,pdf_sha256 text,render_state text,rendered_at timestamptz);
CREATE TABLE receipt(LIKE invoice INCLUDING ALL);
ALTER TABLE receipt ADD COLUMN payment_id uuid;
ALTER TABLE receipt ADD COLUMN invoice_id uuid;
CREATE TABLE brand_asset(id uuid,asset_version int,checksum_sha256 text,image_data bytea);
CREATE TABLE production_task(id uuid PRIMARY KEY,status text,created_by uuid,assigned_technician_id uuid,started_at timestamptz,ended_at timestamptz,failure_reason text,
 created_at timestamptz,delivery_hours int,delivery_deadline_at timestamptz);
CREATE TABLE task_order_line(task_id uuid,order_line_id uuid,position int);
CREATE TABLE task_order_line_claim(order_line_id uuid,first_task_id uuid);
CREATE TABLE application_option(code text,name_ar text,active boolean);
CREATE TABLE task_line_application_option(task_id uuid,order_line_id uuid,option_code text,label_snapshot text);
CREATE TABLE file_object(id uuid PRIMARY KEY,uploader_id uuid,byte_size bigint,sha256 text);
CREATE TABLE task_attachment(task_id uuid,file_id uuid,attached_by uuid,order_line_id uuid);
CREATE TABLE complaint(id uuid PRIMARY KEY,submitted_by uuid,anonymous boolean,type_code text,title text,body text,created_at timestamptz,status text,decision_reply text,decided_by uuid,decided_at timestamptz,version bigint);
CREATE TABLE complaint_attachment(complaint_id uuid,file_id uuid,submitted_by uuid,position int);
CREATE TABLE order_review_event(id uuid PRIMARY KEY,order_id uuid,actor_id uuid,action text,note text,order_version bigint,created_at timestamptz);
CREATE TABLE restore_fixture_identity(run_id text,scenario text);

INSERT INTO app_user VALUES
 ('00000000-0000-0000-0000-000000000001',true),('00000000-0000-0000-0000-000000000002',true),
 ('00000000-0000-0000-0000-000000000003',true),('00000000-0000-0000-0000-000000000004',false);
INSERT INTO app_role VALUES ('00000000-0000-0000-0000-000000000010','SYSTEM_MANAGER',true);
INSERT INTO user_role VALUES ('00000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000010'),
 ('00000000-0000-0000-0000-000000000003','00000000-0000-0000-0000-000000000010');
INSERT INTO role_permission VALUES ('00000000-0000-0000-0000-000000000010','users.manage'),('00000000-0000-0000-0000-000000000010','roles.manage');
INSERT INTO manager_bootstrap VALUES(1,'2026-09-01T00:00:00Z','00000000-0000-0000-0000-000000000002');
INSERT INTO sales_order VALUES
 ('00000000-0000-0000-0000-000000000100','PAID',100,15,115,'00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000900',true,'ACCEPTED','Approved earlier','00000000-0000-0000-0000-000000000004','2026-09-01T00:03:00Z',6,2,'MIXED'),
 ('00000000-0000-0000-0000-000000000110','PENDING_PAYMENT',100,15,115,'00000000-0000-0000-0000-000000000001',NULL,true,'PENDING',NULL,NULL,NULL,4,4,'CONFIGURED'),
 ('00000000-0000-0000-0000-000000000120','PAID',100,15,115,'00000000-0000-0000-0000-000000000001',NULL,false,'NONE',NULL,NULL,NULL,1,0,'CONFIGURED');
INSERT INTO order_line VALUES
 ('00000000-0000-0000-0000-000000000200','00000000-0000-0000-0000-000000000100',1,'00000000-0000-0000-0000-000000000500','Historic sign',100,15,115,true),
 ('00000000-0000-0000-0000-000000000210','00000000-0000-0000-0000-000000000110',1,'00000000-0000-0000-0000-000000000500','Reviewed draft',100,15,115,true),
 ('00000000-0000-0000-0000-000000000220','00000000-0000-0000-0000-000000000120',1,'00000000-0000-0000-0000-000000000500','Legacy sign',100,15,115,false);
INSERT INTO order_payment VALUES
 ('00000000-0000-0000-0000-000000000300','00000000-0000-0000-0000-000000000100','00000000-0000-0000-0000-000000000001','2026-09-01T01:00:00Z',50,7.5,57.5),
 ('00000000-0000-0000-0000-000000000301','00000000-0000-0000-0000-000000000100','00000000-0000-0000-0000-000000000001','2026-09-01T02:00:00Z',50,7.5,57.5),
 ('00000000-0000-0000-0000-000000000320','00000000-0000-0000-0000-000000000120','00000000-0000-0000-0000-000000000001','2026-09-01T01:00:00Z',100,15,115);
INSERT INTO invoice(id,order_id,number,number_value,issued_by,issued_at,snapshot_html,template_version,render_state)
 VALUES ('00000000-0000-0000-0000-000000000900','00000000-0000-0000-0000-000000000100','I-00000001',1,'00000000-0000-0000-0000-000000000001','2026-09-01T00:30:00Z','<html>Historical invoice</html>','invoice-v2','PENDING');
INSERT INTO receipt(id,order_id,number,number_value,issued_by,issued_at,snapshot_html,template_version,render_state,payment_id,invoice_id)
 SELECT CASE WHEN p.id::text LIKE '%300' THEN '00000000-0000-0000-0000-000000000400'::uuid WHEN p.id::text LIKE '%301' THEN '00000000-0000-0000-0000-000000000401'::uuid ELSE '00000000-0000-0000-0000-000000000420'::uuid END,
 p.order_id,CASE WHEN p.id::text LIKE '%300' THEN 'R-00000001' WHEN p.id::text LIKE '%301' THEN 'R-00000002' ELSE 'R-00000003' END,
 CASE WHEN p.id::text LIKE '%300' THEN 1 WHEN p.id::text LIKE '%301' THEN 2 ELSE 3 END,
 p.confirmed_by,p.paid_at,'<html>Historical payment document</html>',
 CASE WHEN p.id::text LIKE '%300' THEN 'installment-receipt-v1' WHEN p.id::text LIKE '%301' THEN 'tax-invoice-preview-v3' ELSE 'tax-invoice-preview-v2' END,
 'PENDING',p.id,o.invoice_id FROM order_payment p JOIN sales_order o ON o.id=p.order_id;
-- Exact current payload fields, including full-order snapshots on both installments.
UPDATE invoice d SET snapshot_json=jsonb_build_object('schemaVersion',1,'documentType','INVOICE','number',d.number,'issuedBy',d.issued_by,'issuedAt',d.issued_at,
 'company',jsonb_build_object('legalName','Historical company name'),'assets',jsonb_build_object('templateVersion',d.template_version,'logoAssetId',NULL,'logoVersion',NULL),
 'order',jsonb_build_object('id',o.id,'totals',jsonb_build_object('net','100.00','vat','15.00','gross','115.00'),
 'lines',(SELECT jsonb_agg(jsonb_build_object('position',l.position,'catalogItemId',l.catalog_item_id,'nameAr',l.name_snapshot,'netAmount','100.00','vatAmount','15.00','grossAfterDiscount','115.00')) FROM order_line l WHERE l.order_id=o.id)))
 FROM sales_order o WHERE o.id=d.order_id;
UPDATE receipt d SET snapshot_json=jsonb_build_object('schemaVersion',1,'documentType','RECEIPT','number',d.number,'issuedBy',d.issued_by,'issuedAt',d.issued_at,
 'paymentId',p.id,'paidNet',p.net_amount::text,'paidVat',p.vat_amount::text,'paidGross',p.gross_amount::text,'invoiceIdAtPayment',d.invoice_id,
 'invoiceNumberAtPayment',(SELECT number FROM invoice WHERE id=d.invoice_id),'company',jsonb_build_object('legalName','Historical company name'),
 'assets',jsonb_build_object('templateVersion',d.template_version,'logoAssetId',NULL,'logoVersion',NULL),
 'order',jsonb_build_object('id',o.id,'totals',jsonb_build_object('net','100.00','vat','15.00','gross','115.00'),
 'lines',(SELECT jsonb_agg(jsonb_build_object('position',l.position,'catalogItemId',l.catalog_item_id,'nameAr',l.name_snapshot,'netAmount','100.00','vatAmount','15.00','grossAfterDiscount','115.00')) FROM order_line l WHERE l.order_id=o.id)))
 || CASE WHEN d.template_version='tax-invoice-preview-v2' THEN '{}'::jsonb ELSE
 jsonb_build_object('totalPaid',CASE WHEN d.number_value=1 THEN '57.50' ELSE '115.00' END,'remainingBalance',CASE WHEN d.number_value=1 THEN '57.50' ELSE '0.00' END,
 'paymentDocumentKind',CASE WHEN d.number_value=1 THEN 'INSTALLMENT_RECEIPT' ELSE 'FULL_INVOICE' END) END
 FROM order_payment p JOIN sales_order o ON o.id=p.order_id WHERE p.id=d.payment_id;
INSERT INTO production_task VALUES
 ('00000000-0000-0000-0000-000000000600','COMPLETED','00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000001','2026-09-01T03:10:00Z','2026-09-01T03:11:00Z',NULL,'2026-09-01T03:00:00Z',2,'2026-09-01T05:00:00Z'),
 ('00000000-0000-0000-0000-000000000602','CREATED','00000000-0000-0000-0000-000000000001',NULL,NULL,NULL,NULL,'2026-09-01T03:00:00Z',NULL,NULL);
INSERT INTO task_order_line VALUES('00000000-0000-0000-0000-000000000600','00000000-0000-0000-0000-000000000200',1);
INSERT INTO task_order_line_claim VALUES('00000000-0000-0000-0000-000000000200','00000000-0000-0000-0000-000000000600'),
 ('00000000-0000-0000-0000-000000000220','00000000-0000-0000-0000-000000000601');
INSERT INTO application_option VALUES('FOREX','Renamed live label',false);
INSERT INTO task_line_application_option VALUES('00000000-0000-0000-0000-000000000600','00000000-0000-0000-0000-000000000200','FOREX','Historical label');
INSERT INTO file_object VALUES('00000000-0000-0000-0000-000000000800','00000000-0000-0000-0000-000000000001',7,repeat('a',64)),
 ('00000000-0000-0000-0000-000000000801','00000000-0000-0000-0000-000000000001',72,repeat('b',64));
INSERT INTO task_attachment VALUES('00000000-0000-0000-0000-000000000600','00000000-0000-0000-0000-000000000800','00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000200');
INSERT INTO complaint VALUES
 ('00000000-0000-0000-0000-000000000810','00000000-0000-0000-0000-000000000001',true,'OTHER','Pending complaint','Original body','2026-09-01T03:00:00Z','PENDING',NULL,NULL,NULL,0),
 ('00000000-0000-0000-0000-000000000811','00000000-0000-0000-0000-000000000001',false,'OTHER','Accepted complaint','Original body','2026-09-01T03:00:00Z','ACCEPTED','Resolved','00000000-0000-0000-0000-000000000004','2026-09-01T04:00:00Z',1),
 ('00000000-0000-0000-0000-000000000812','00000000-0000-0000-0000-000000000001',false,'OTHER','Rejected complaint','Original body','2026-09-01T03:00:00Z','REJECTED','Explanation','00000000-0000-0000-0000-000000000004','2026-09-01T04:00:00Z',1);
INSERT INTO complaint_attachment VALUES('00000000-0000-0000-0000-000000000812','00000000-0000-0000-0000-000000000801','00000000-0000-0000-0000-000000000001',1);
INSERT INTO order_review_event VALUES
 ('00000000-0000-0000-0000-000000000700','00000000-0000-0000-0000-000000000100','00000000-0000-0000-0000-000000000004','INVESTIGATE','Required proof',1,'2026-09-01T00:02:00Z'),
 ('00000000-0000-0000-0000-000000000701','00000000-0000-0000-0000-000000000100','00000000-0000-0000-0000-000000000004','ACCEPT','Approved earlier',2,'2026-09-01T00:03:00Z'),
 ('00000000-0000-0000-0000-000000000710','00000000-0000-0000-0000-000000000110','00000000-0000-0000-0000-000000000004','INVESTIGATE','Old question',1,'2026-09-01T00:01:00Z'),
 ('00000000-0000-0000-0000-000000000711','00000000-0000-0000-0000-000000000110','00000000-0000-0000-0000-000000000001','RESET',NULL,2,'2026-09-01T00:02:00Z');

-- Columns retained by every current issue-time order document. Test snapshots
-- use these saved values; live catalog/company/user labels are not consulted.
ALTER TABLE sales_order ADD COLUMN number_value bigint;
ALTER TABLE sales_order ADD COLUMN created_at timestamptz;
ALTER TABLE sales_order ADD COLUMN customer_name text;
ALTER TABLE sales_order ADD COLUMN customer_phone text;
ALTER TABLE sales_order ADD COLUMN buyer_vat_number text;
ALTER TABLE sales_order ADD COLUMN buyer_address text;
ALTER TABLE sales_order ADD COLUMN billing_type text;
ALTER TABLE sales_order ADD COLUMN buyer_id_type text;
ALTER TABLE sales_order ADD COLUMN buyer_id_number text;
ALTER TABLE sales_order ADD COLUMN total_before_discount numeric(16,2);
ALTER TABLE sales_order ADD COLUMN discount_amount numeric(16,2);
UPDATE sales_order SET number_value=100,created_at='2026-09-01T00:00:00Z',customer_name='Historical customer',customer_phone='0512345678',
 billing_type='CUSTOMER',total_before_discount=115,discount_amount=0;
ALTER TABLE order_line ADD COLUMN category_code_snapshot text;
ALTER TABLE order_line ADD COLUMN category_name_snapshot text;
ALTER TABLE order_line ADD COLUMN kind_snapshot text;
ALTER TABLE order_line ADD COLUMN unit_snapshot text;
ALTER TABLE order_line ADD COLUMN quantity numeric(12,3);
ALTER TABLE order_line ADD COLUMN catalog_price_gross_snapshot numeric(16,2);
ALTER TABLE order_line ADD COLUMN applied_unit_price_gross numeric(16,2);
ALTER TABLE order_line ADD COLUMN gross_before_discount numeric(16,2);
ALTER TABLE order_line ADD COLUMN discount_amount numeric(16,2);
ALTER TABLE order_line ADD COLUMN vat_rate_pct int;
UPDATE order_line SET category_code_snapshot='SIGNAGE',category_name_snapshot='Historical category',kind_snapshot='PRODUCT',unit_snapshot='piece',
 quantity=1,catalog_price_gross_snapshot=115,applied_unit_price_gross=115,gross_before_discount=115,discount_amount=0,vat_rate_pct=15;
UPDATE invoice d SET snapshot_json=jsonb_set(snapshot_json,'{order}',(snapshot_json->'order')||
 jsonb_build_object('number',lpad(o.number_value::text,8,'0'),'createdAt',o.created_at,
 'buyer',jsonb_build_object('name',o.customer_name,'phone',o.customer_phone,'vatNumber',o.buyer_vat_number,'address',o.buyer_address,'billingType',o.billing_type,'idType',o.buyer_id_type,'idNumber',o.buyer_id_number),
 'totals',(snapshot_json#>'{order,totals}')||jsonb_build_object('beforeDiscount','115.00','discount','0.00'),
 'lines',(SELECT jsonb_agg((snapshot_json#>'{order,lines,0}')||jsonb_build_object('categoryCode',l.category_code_snapshot,'categoryNameAr',l.category_name_snapshot,'kind',l.kind_snapshot,'unit',l.unit_snapshot,
 'quantity',l.quantity::text,'catalogUnitGross',l.catalog_price_gross_snapshot::text,'appliedUnitGross',l.applied_unit_price_gross::text,'grossBeforeDiscount',l.gross_before_discount::text,'discountAmount',l.discount_amount::text,'vatRatePercent',l.vat_rate_pct)) FROM order_line l WHERE l.order_id=o.id))) FROM sales_order o WHERE o.id=d.order_id;
UPDATE receipt d SET snapshot_json=jsonb_set(snapshot_json,'{order}',(snapshot_json->'order')||
 jsonb_build_object('number',lpad(o.number_value::text,8,'0'),'createdAt',o.created_at,
 'buyer',jsonb_build_object('name',o.customer_name,'phone',o.customer_phone,'vatNumber',o.buyer_vat_number,'address',o.buyer_address,'billingType',o.billing_type,'idType',o.buyer_id_type,'idNumber',o.buyer_id_number),
 'totals',(snapshot_json#>'{order,totals}')||jsonb_build_object('beforeDiscount','115.00','discount','0.00'),
 'lines',(SELECT jsonb_agg((snapshot_json#>'{order,lines,0}')||jsonb_build_object('categoryCode',l.category_code_snapshot,'categoryNameAr',l.category_name_snapshot,'kind',l.kind_snapshot,'unit',l.unit_snapshot,
 'quantity',l.quantity::text,'catalogUnitGross',l.catalog_price_gross_snapshot::text,'appliedUnitGross',l.applied_unit_price_gross::text,'grossBeforeDiscount',l.gross_before_discount::text,'discountAmount',l.discount_amount::text,'vatRatePercent',l.vat_rate_pct)) FROM order_line l WHERE l.order_id=o.id))) FROM sales_order o WHERE o.id=d.order_id;

-- Executed only by ProductionScaleIntegrityTests on the physically owned cluster.
-- Each batch commits with all live constraints/triggers enabled. No replica mode.
INSERT INTO scale_batch
SELECT n,md5('scale40-order-'||n)::uuid,md5('scale40-line-a-'||n)::uuid,
 md5('scale40-line-b-'||n)::uuid,md5('scale40-user-'||(1+n%100))::uuid,
 md5('scale40-item-'||(1+n%100))::uuid,
 (1+(n%2000)::numeric/1000)::numeric(12,3),((1+n%100)*1.15)::numeric(16,2),
 round(((1+n%100)*1.15)*(1+(n%2000)::numeric/1000),2),
 round(round(((1+n%100)*1.15)*(1+(n%2000)::numeric/1000),2)/1.15,2),
 CASE WHEN n%5=0 THEN timestamptz '2026-09-04 21:00:00+00'+(n%30)*interval '1 day'
 ELSE timestamptz '2025-10-04 21:00:00+00'+(n%365)*interval '1 day' END
 +(n*7919%86400)*interval '1 second'
FROM generate_series(@FIRST@,@LAST@) n;

INSERT INTO sales_order(id,number_value,created_by,customer_name,customer_phone,pricing_mode,
 total_before_discount,discount_amount,net_amount,vat_amount,gross_total,
 manual_review_required,review_status,created_at,updated_at)
SELECT id,nextval('order_number_seq'),creator,'Scale qualification '||n,'0500000000',
 CASE WHEN n%10=0 THEN 'MANUAL' ELSE 'CATALOG' END,2*g,0,2*net,2*(g-net),2*g,
 n%10=0,CASE WHEN n%10=0 THEN 'PENDING' ELSE 'NONE' END,at,at FROM scale_batch;
INSERT INTO order_line(id,order_id,position,catalog_item_id,category_id,category_code_snapshot,
 category_name_snapshot,kind_snapshot,name_snapshot,unit_snapshot,catalog_price_gross_snapshot,
 applied_unit_price_gross,quantity,vat_rate_pct,gross_before_discount,discount_amount,
 net_amount,vat_amount,gross_after_discount,manual_price_used)
SELECT CASE WHEN pos=1 THEN line_a ELSE line_b END,id,pos,item,
 '00000000-0000-4000-8000-000000000001','PRINTING','الطباعة','PRODUCT',
 'Scale item '||(1+n%100),'قطعة',unit,unit,qty,15,g,0,net,g-net,g,n%10=0
FROM scale_batch CROSS JOIN generate_series(1,2) pos;

INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,snapshot_json,snapshot_html,template_version)
SELECT md5('scale40-invoice-'||n)::uuid,id,nextval('invoice_number_seq'),creator,
 at+interval '30 minutes',jsonb_build_object('syntheticScaleFixture',true,'gross',2*g),
 '<p>Internal scale fixture; not fiscal</p>','scale40-fixture'
FROM scale_batch WHERE n%2=1 OR n%16=0;
UPDATE sales_order o SET invoice_id=md5('scale40-invoice-'||b.n)::uuid
FROM scale_batch b WHERE o.id=b.id AND (b.n%2=1 OR b.n%16=0);

INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,net_amount,vat_amount,gross_amount)
SELECT md5('scale40-payment-a-'||n)::uuid,id,md5('scale40-user-'||(213+n%10))::uuid,
 at+interval '1 hour',0.01,0,0.01 FROM scale_batch WHERE n%4<>0;
INSERT INTO receipt(id,payment_id,order_id,invoice_id,number_value,issued_by,issued_at,
 snapshot_json,snapshot_html,template_version)
SELECT md5('scale40-receipt-a-'||n)::uuid,md5('scale40-payment-a-'||n)::uuid,id,
 CASE WHEN n%2=1 THEN md5('scale40-invoice-'||n)::uuid END,
 nextval('receipt_number_seq'),md5('scale40-user-'||(213+n%10))::uuid,at+interval '1 hour 5 seconds',
 jsonb_build_object('syntheticScaleFixture',true,'gross',0.01),'<p>Internal installment fixture</p>','scale40-fixture'
FROM scale_batch WHERE n%4<>0;
UPDATE sales_order o SET status='PARTIALLY_PAID',version=version+1,updated_at=b.at+interval '1 hour'
FROM scale_batch b WHERE o.id=b.id AND b.n%4<>0;
INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,net_amount,vat_amount,gross_amount)
SELECT md5('scale40-payment-b-'||n)::uuid,id,md5('scale40-user-'||(213+n%10))::uuid,
 at+interval '90 minutes',2*net-0.01,2*(g-net),2*g-0.01 FROM scale_batch WHERE n%4 IN(1,3);
INSERT INTO receipt(id,payment_id,order_id,invoice_id,number_value,issued_by,issued_at,
 snapshot_json,snapshot_html,template_version)
SELECT md5('scale40-receipt-b-'||n)::uuid,md5('scale40-payment-b-'||n)::uuid,id,
 md5('scale40-invoice-'||n)::uuid,nextval('receipt_number_seq'),md5('scale40-user-'||(213+n%10))::uuid,
 at+interval '90 minutes 5 seconds',jsonb_build_object('syntheticScaleFixture',true,'gross',2*g-0.01),
 '<p>Internal remaining installment</p>','scale40-fixture' FROM scale_batch WHERE n%4 IN(1,3);
UPDATE sales_order o SET status='PAID',version=version+1,updated_at=b.at+interval '90 minutes'
FROM scale_batch b WHERE o.id=b.id AND b.n%4 IN(1,3);
INSERT INTO order_refund(id,order_id,payment_id,confirmed_by,refunded_at,net_amount,vat_amount,gross_amount)
SELECT md5('scale40-refund-'||n)::uuid,id,md5('scale40-payment-a-'||n)::uuid,
 md5('scale40-user-201')::uuid,at+interval '2 hours',2*net,2*(g-net),2*g
FROM scale_batch WHERE n%4=3;
UPDATE sales_order o SET status='REFUNDED',version=version+1,updated_at=b.at+interval '2 hours'
FROM scale_batch b WHERE o.id=b.id AND b.n%4=3;

UPDATE sales_order o SET review_status='ACCEPTED',reviewed_by=md5('scale40-user-201')::uuid,
 reviewed_at=b.at+interval '3 hours',review_version=review_version+1,version=version+1,
 updated_at=b.at+interval '3 hours' FROM scale_batch b WHERE o.id=b.id AND b.n%10=0;
INSERT INTO order_review_event(id,order_id,actor_id,action,note,order_version,created_at)
SELECT md5('scale40-review-'||b.n)::uuid,b.id,md5('scale40-user-201')::uuid,
 'ACCEPT','Scale qualification decision',o.version,b.at+interval '3 hours'
FROM scale_batch b JOIN sales_order o ON o.id=b.id WHERE b.n%10=0;

INSERT INTO production_task(id,number_value,created_by,title,created_at,updated_at,delivery_hours,delivery_deadline_at)
SELECT md5('scale40-task-'||n)::uuid,nextval('task_number_seq'),creator,'Scale task '||n,
 at+interval '2 hours',at+interval '2 hours',24,at+interval '26 hours'
FROM scale_batch WHERE n%4 IN(1,2);
INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position)
SELECT md5('scale40-task-'||n)::uuid,md5('scale40-file-'||(1+n%100))::uuid,
 creator,'DESIGN',1 FROM scale_batch WHERE n%4 IN(1,2);
INSERT INTO task_order_line(task_id,order_line_id,position)
SELECT md5('scale40-task-'||n)::uuid,line_a,1 FROM scale_batch WHERE n%4 IN(1,2);
UPDATE production_task t SET status='IN_PROGRESS',assigned_technician_id=md5('scale40-user-'||(203+b.n%10))::uuid,
 started_at=b.at+interval '3 hours',updated_at=b.at+interval '3 hours',version=version+1
FROM scale_batch b WHERE t.id=md5('scale40-task-'||b.n)::uuid AND b.n%8 IN(2,5,6);
UPDATE production_task t SET status=CASE WHEN b.n%8=5 THEN 'COMPLETED' ELSE 'FAILED' END,
 ended_at=b.at+interval '4 hours',updated_at=b.at+interval '4 hours',version=version+1,
 failure_reason=CASE WHEN b.n%8=6 THEN 'Synthetic failure outcome' END
FROM scale_batch b WHERE t.id=md5('scale40-task-'||b.n)::uuid AND b.n%8 IN(5,6);

INSERT INTO complaint(id,submitted_by,anonymous,type_code,title,body,created_at)
SELECT md5('scale40-complaint-'||n)::uuid,creator,n%20=1,'BILLING','Scale complaint '||n,
 'Synthetic qualification complaint, not a production customer record.',at
FROM scale_batch WHERE n%10=1;
UPDATE complaint c SET status=CASE WHEN b.n%40=1 THEN 'ACCEPTED' ELSE 'REJECTED' END,
 decision_reply='Recorded synthetic decision reply',decided_by=md5('scale40-user-201')::uuid,
 decided_at=b.at+interval '1 day',version=version+1
FROM scale_batch b WHERE c.id=md5('scale40-complaint-'||b.n)::uuid AND b.n%20=1;

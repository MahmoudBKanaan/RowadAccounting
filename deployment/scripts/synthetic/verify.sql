\set ON_ERROR_STOP on
DO $$ BEGIN
  IF current_database() <> 'rowad_dev' THEN
    RAISE EXCEPTION 'Synthetic verification is limited to rowad_dev';
  END IF;
END $$;
CREATE TEMP TABLE synthetic_table_counts(table_name text, row_count bigint);
DO $$
DECLARE t record;
BEGIN
  FOR t IN SELECT tablename FROM pg_tables WHERE schemaname='public' ORDER BY tablename LOOP
    EXECUTE format('INSERT INTO synthetic_table_counts SELECT %L,count(*) FROM %I',
                   t.tablename,t.tablename);
  END LOOP;
END $$;
SELECT * FROM synthetic_table_counts ORDER BY table_name;
SELECT 'EMPTY_TABLES' AS check_name,string_agg(table_name,', ' ORDER BY table_name) AS value
FROM synthetic_table_counts WHERE row_count=0;
SELECT 'CATALOGUE_COUNTS' AS check_name,
       (SELECT count(*) FROM catalog_category) AS categories,
       (SELECT count(*) FROM catalog_item) AS items,
       (SELECT count(*) FROM catalog_option) AS options;
SELECT 'ORDER_STATES' AS check_name,status,count(*) FROM sales_order GROUP BY status ORDER BY status;
SELECT 'TASK_STATES' AS check_name,status,count(*) FROM production_task GROUP BY status ORDER BY status;
SELECT 'REPORT_STATES' AS check_name,report_type,state,count(*) FROM report_job
GROUP BY report_type,state ORDER BY report_type,state;
SELECT 'MANUAL_REVIEW' AS check_name,count(*) FROM sales_order WHERE manual_review_required;
SELECT 'INVALID_ORDER_TOTALS' AS check_name,count(*) FROM sales_order
WHERE round(net_amount+vat_amount,2)<>gross_total
   OR round(total_before_discount-discount_amount,2)<>gross_total;
SELECT 'BROKEN_TASK_LINKS' AS check_name,count(*) FROM task_order_line x
JOIN production_task t ON t.id=x.task_id JOIN order_line l ON l.id=x.order_line_id
JOIN sales_order o ON o.id=l.order_id WHERE t.created_by<>o.created_by;

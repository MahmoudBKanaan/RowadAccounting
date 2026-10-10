-- Read-only commercial inventory. Run with an approved connection; never embed credentials.
-- Export names, exact units, state, price rules, versions and Flyway identity, not customer/user data.
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
SELECT json_build_object(
  'schemaVersion',1,
  'database',current_database(),
  'serverVersion',current_setting('server_version'),
  'serverVersionNum',current_setting('server_version_num')::integer,
  'capturedAtUtc',to_char(clock_timestamp() AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
  'history',(SELECT coalesce(json_agg(t ORDER BY installed_rank),'[]'::json) FROM
    (SELECT installed_rank,version,script,checksum,success FROM flyway_schema_history WHERE version IS NOT NULL) t),
  'categories',(SELECT coalesce(json_agg(t ORDER BY id),'[]'::json) FROM
    (SELECT id,code,"name_ar" AS "nameAr",active,version FROM catalog_category) t),
  'items',(SELECT coalesce(json_agg(t ORDER BY id),'[]'::json) FROM
    (SELECT id,source_code AS "sourceCode",name_ar AS "nameAr",category_id AS "categoryId",kind,unit,
      gross_price::text AS "grossPrice",active,version,description_ar AS "descriptionAr",material_ar AS "materialAr",
      delivery_hours AS "deliveryHours",warranty_ar AS "warrantyAr" FROM catalog_item) t),
  'options',(SELECT coalesce(json_agg(t ORDER BY "catalogItemId",position,id),'[]'::json) FROM
    (SELECT id,catalog_item_id AS "catalogItemId",position,label_ar AS "labelAr",price_rule AS "priceRule",
      price_value::text AS "priceValue",group_key AS "groupKey" FROM catalog_option) t)
);
COMMIT;

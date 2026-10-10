-- Run only against a classified, approved target with a read-only connection.
-- Pair with catalog-commercial-export.sql during a controlled configuration freeze.
-- Contains staff names/roles; keep protected. Never exports passwords, tokens or balances.
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
SELECT json_build_object(
 'schemaVersion',1,
 'company',(SELECT row_to_json(c) FROM (SELECT legal_name AS "legalName",
  commercial_registration AS "commercialRegistration",vat_registration AS "vatRegistration",
  address,phone,email,website,version FROM company_settings WHERE id=1)c),
 'users',(SELECT coalesce(json_agg(u ORDER BY id),'[]'::json) FROM
  (SELECT id,username,display_name AS "displayName",active,version,
   (SELECT coalesce(json_agg(role_id ORDER BY role_id),'[]'::json) FROM user_role WHERE user_id=app_user.id) AS "roleIds"
   FROM app_user)u),
 'roles',(SELECT coalesce(json_agg(r ORDER BY id),'[]'::json) FROM
  (SELECT id,code,name_ar AS "nameAr",protected FROM app_role)r)
);
COMMIT;

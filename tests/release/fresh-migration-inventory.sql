-- Read-only evidence from the independently initialized, marked native cluster.
SELECT jsonb_build_object(
 'serverVersion',current_setting('server_version'),
 'database',current_database(),
 'history',coalesce((SELECT jsonb_agg(to_jsonb(h) ORDER BY installed_rank) FROM public.flyway_schema_history h),'[]'::jsonb),
 'tables',coalesce((SELECT jsonb_agg(jsonb_build_object('name',c.relname,'owner',pg_get_userbyid(c.relowner)) ORDER BY c.relname)
   FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public' AND c.relkind='r'),'[]'::jsonb),
 'columns',coalesce((SELECT jsonb_agg(to_jsonb(x) ORDER BY table_name,ordinal_position) FROM
   (SELECT table_name,column_name,ordinal_position,data_type,udt_name,is_nullable,column_default,numeric_precision,numeric_scale
    FROM information_schema.columns WHERE table_schema='public') x),'[]'::jsonb),
 'functions',coalesce((SELECT jsonb_agg(jsonb_build_object('name',p.proname,'arguments',pg_get_function_identity_arguments(p.oid),
    'owner',pg_get_userbyid(p.proowner),'securityDefiner',p.prosecdef,'body',p.prosrc,'definition',pg_get_functiondef(p.oid)) ORDER BY p.proname)
   FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace WHERE n.nspname='public' AND p.prokind='f'),'[]'::jsonb),
 'indexes',coalesce((SELECT jsonb_agg(jsonb_build_object('name',c.relname,'table',t.relname,'valid',i.indisvalid,
    'ready',i.indisready,'live',i.indislive,'unique',i.indisunique,'definition',pg_get_indexdef(i.indexrelid)) ORDER BY c.relname)
   FROM pg_index i JOIN pg_class c ON c.oid=i.indexrelid JOIN pg_class t ON t.oid=i.indrelid
   JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public'),'[]'::jsonb),
 'constraints',coalesce((SELECT jsonb_agg(jsonb_build_object('name',c.conname,'table',t.relname,'type',c.contype,
    'validated',c.convalidated,'deferrable',c.condeferrable,'initiallyDeferred',c.condeferred,'definition',pg_get_constraintdef(c.oid)) ORDER BY t.relname,c.conname)
   FROM pg_constraint c JOIN pg_class t ON t.oid=c.conrelid JOIN pg_namespace n ON n.oid=t.relnamespace WHERE n.nspname='public'),'[]'::jsonb),
 'triggers',coalesce((SELECT jsonb_agg(jsonb_build_object('name',t.tgname,'table',c.relname,'enabled',t.tgenabled,
    'deferrable',t.tgdeferrable,'initiallyDeferred',t.tginitdeferred,'definition',pg_get_triggerdef(t.oid)) ORDER BY c.relname,t.tgname)
   FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid JOIN pg_namespace n ON n.oid=c.relnamespace
   WHERE n.nspname='public' AND NOT t.tgisinternal),'[]'::jsonb),
 'sequences',coalesce((SELECT jsonb_agg(to_jsonb(s) ORDER BY sequencename) FROM pg_sequences s WHERE schemaname='public'),'[]'::jsonb),
 'runtimePrivileges',coalesce((SELECT jsonb_agg(jsonb_build_object('table',c.relname,'select',has_table_privilege('rowad_runtime',c.oid,'SELECT'),
    'insert',has_table_privilege('rowad_runtime',c.oid,'INSERT'),'update',has_table_privilege('rowad_runtime',c.oid,'UPDATE'),
    'delete',has_table_privilege('rowad_runtime',c.oid,'DELETE'),'truncate',has_table_privilege('rowad_runtime',c.oid,'TRUNCATE'),
    'references',has_table_privilege('rowad_runtime',c.oid,'REFERENCES'),'trigger',has_table_privilege('rowad_runtime',c.oid,'TRIGGER')) ORDER BY c.relname)
   FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public' AND c.relkind='r'),'[]'::jsonb),
 'columnGrants',coalesce((SELECT jsonb_agg(to_jsonb(x) ORDER BY table_name,column_name,privilege_type)
   FROM (SELECT table_name,column_name,grantee,privilege_type,is_grantable FROM information_schema.column_privileges
    WHERE table_schema='public' AND grantee='rowad_runtime') x),'[]'::jsonb),
 'tableGrants',coalesce((SELECT jsonb_agg(to_jsonb(x) ORDER BY table_name,grantee,privilege_type)
   FROM (SELECT table_name,grantee,privilege_type,is_grantable FROM information_schema.table_privileges WHERE table_schema='public') x),'[]'::jsonb),
 'roles',coalesce((SELECT jsonb_agg(to_jsonb(x) ORDER BY rolname) FROM
   (SELECT rolname,rolsuper,rolinherit,rolcreaterole,rolcreatedb,rolcanlogin,rolreplication,rolbypassrls
    FROM pg_roles WHERE rolname IN ('rowad_runtime','rowad_migrator')) x),'[]'::jsonb),
 'runtimeSchemaCreate',has_schema_privilege('rowad_runtime','public','CREATE'),
 'runtimeMigratorMember',pg_has_role('rowad_runtime','rowad_migrator','MEMBER'),
 'permissions',(SELECT jsonb_agg(to_jsonb(p) ORDER BY permission_key) FROM permission p),
 'appRoles',(SELECT jsonb_agg(to_jsonb(r) ORDER BY code) FROM app_role r),
 'rolePermissions',(SELECT jsonb_agg(jsonb_build_object('role',r.code,'permission',rp.permission_key) ORDER BY r.code,rp.permission_key)
    FROM role_permission rp JOIN app_role r ON r.id=rp.role_id),
 'catalogCategories',(SELECT jsonb_agg(to_jsonb(c) ORDER BY code) FROM catalog_category c),
 'catalogItems',(SELECT jsonb_agg(to_jsonb(c) ORDER BY id) FROM catalog_item c),
 'catalogOptions',(SELECT jsonb_agg(to_jsonb(c) ORDER BY catalog_item_id,position) FROM catalog_option c),
 'applicationOptions',(SELECT jsonb_agg(to_jsonb(a) ORDER BY code) FROM application_option a),
 'companySettings',(SELECT to_jsonb(c) FROM company_settings c WHERE id=1),
 'managerBootstrap',(SELECT to_jsonb(b) FROM manager_bootstrap b WHERE singleton_id=1),
 'businessCounts',jsonb_build_object('users',(SELECT count(*) FROM app_user),'orders',(SELECT count(*) FROM sales_order),
   'payments',(SELECT count(*) FROM order_payment),'refunds',(SELECT count(*) FROM order_refund),'invoices',(SELECT count(*) FROM invoice),
   'receipts',(SELECT count(*) FROM receipt),'tasks',(SELECT count(*) FROM production_task),'files',(SELECT count(*) FROM file_object),
   'complaints',(SELECT count(*) FROM complaint),'reviews',(SELECT count(*) FROM order_review_event))
);

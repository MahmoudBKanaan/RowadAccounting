\set ON_ERROR_STOP on
-- This session guard is supplied only after the host validates isolated labels.
BEGIN;
DO $$ BEGIN
  IF current_database() <> 'rowad' OR
     current_setting('rowad.restore_drill_project', true) !~ '^rowad-restore-[a-z0-9-]{1,40}$' OR
     current_setting('rowad.restore_drill_project', true) IS NULL THEN
    RAISE EXCEPTION 'Only an identified isolated restore drill may provision fixture accounts';
  END IF;
  IF EXISTS (SELECT 1 FROM app_user WHERE normalized_username LIKE 'restore_drill_%') THEN
    RAISE EXCEPTION 'Restore drill account collision; retained users must not be overwritten';
  END IF;
  IF (SELECT count(*) FROM app_role WHERE code IN ('SYSTEM_MANAGER','EMPLOYEE','CASHIER','TECHNICIAN')) <> 4 THEN
    RAISE EXCEPTION 'Required restore-drill roles are missing';
  END IF;
END $$;
WITH actors(username, display_name) AS (VALUES
 ('restore_drill_manager','مدير تمرين استعادة'),('restore_drill_employee','موظف تمرين استعادة'),
 ('restore_drill_cashier','كاشير تمرين استعادة'),('restore_drill_technician','فني تمرين استعادة'))
INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password)
SELECT md5('rowad-restore-drill-' || username)::uuid,username,username,display_name,
 '$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC',false FROM actors;
WITH actors(username,role_code) AS (VALUES
 ('restore_drill_manager','SYSTEM_MANAGER'),('restore_drill_employee','EMPLOYEE'),
 ('restore_drill_cashier','CASHIER'),('restore_drill_technician','TECHNICIAN'))
INSERT INTO user_role(id,user_id,role_id)
SELECT md5('rowad-restore-drill-role-' || a.username)::uuid,u.id,r.id FROM actors a
JOIN app_user u ON u.normalized_username=a.username JOIN app_role r ON r.code=a.role_code;
COMMIT;

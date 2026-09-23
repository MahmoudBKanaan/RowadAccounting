-- Only for a separately restored, verified, disposable rowad database.
-- Password: Rowad-Test-2026! (BCrypt 12). Never run against the live project.
BEGIN;
DO $$
BEGIN
    IF (SELECT count(*) FROM app_role WHERE code IN
        ('SYSTEM_MANAGER','EMPLOYEE','CASHIER','TECHNICIAN')) <> 4 THEN
        RAISE EXCEPTION 'Restore drill roles are incomplete';
    END IF;
    IF EXISTS (SELECT 1 FROM app_user WHERE username LIKE 'restore_drill_%'
        OR id IN ('00000000-0000-4000-8900-000000000001',
                  '00000000-0000-4000-8900-000000000002',
                  '00000000-0000-4000-8900-000000000003',
                  '00000000-0000-4000-8900-000000000004')) THEN
        RAISE EXCEPTION 'Restore drill account collision; no existing account is overwritten';
    END IF;
    IF EXISTS (SELECT 1 FROM catalog_item WHERE id =
        '00000000-0000-4000-8900-000000000005') THEN
        RAISE EXCEPTION 'Restore drill catalog collision';
    END IF;
END $$;

INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password)
VALUES
 ('00000000-0000-4000-8900-000000000001','restore_drill_manager','restore_drill_manager','مدير تجربة الاستعادة',
  '$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC',false),
 ('00000000-0000-4000-8900-000000000002','restore_drill_employee','restore_drill_employee','موظف تجربة الاستعادة',
  '$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC',false),
 ('00000000-0000-4000-8900-000000000003','restore_drill_cashier','restore_drill_cashier','كاشير تجربة الاستعادة',
  '$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC',false),
 ('00000000-0000-4000-8900-000000000004','restore_drill_technician','restore_drill_technician','فني تجربة الاستعادة',
  '$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC',false);
INSERT INTO user_role(id,user_id,role_id)
SELECT gen_random_uuid(), u.id, r.id FROM
  (VALUES ('restore_drill_manager','SYSTEM_MANAGER'),
          ('restore_drill_employee','EMPLOYEE'),
          ('restore_drill_cashier','CASHIER'),
          ('restore_drill_technician','TECHNICIAN')) x(username,role_code)
JOIN app_user u ON u.username=x.username
JOIN app_role r ON r.code=x.role_code;
INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active)
SELECT '00000000-0000-4000-8900-000000000005', 'صنف تجربة الاستعادة',
       id, 'PRODUCT','قطعة',115.00,true
FROM catalog_category WHERE code='PRINTING';
DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM catalog_item WHERE id=
        '00000000-0000-4000-8900-000000000005') THEN
        RAISE EXCEPTION 'Restore drill catalog category is missing';
    END IF;
END $$;
COMMIT;

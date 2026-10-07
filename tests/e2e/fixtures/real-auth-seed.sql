-- Disposable rowad_test_0205 only. All credentials here are test-only.
-- BCrypt(12) for Rowad-Test-2026!; never use these identities on a live system.
INSERT INTO app_user (id, username, normalized_username, display_name,
                      password_hash, must_change_password)
VALUES
 ('00000000-0000-4000-8500-000000000001','e2e_manager','e2e_manager','مدير اختبار',
  '$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC',false),
 ('00000000-0000-4000-8500-000000000002','e2e_employee','e2e_employee','موظف اختبار',
  '$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC',false),
 ('00000000-0000-4000-8500-000000000003','e2e_cashier','e2e_cashier','كاشير اختبار',
  '$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC',false),
 ('00000000-0000-4000-8500-000000000004','e2e_technician','e2e_technician','فني اختبار',
  '$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC',false),
 ('00000000-0000-4000-8500-000000000005','e2e_forced','e2e_forced','تغيير اختبار',
  '$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC',true),
 ('00000000-0000-4000-8500-000000000006','e2e_manager_employee','e2e_manager_employee','مدير وموظف اختبار',
  '$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC',false),
 ('00000000-0000-4000-8500-000000000007','e2e_manager_cashier','e2e_manager_cashier','مدير وكاشير اختبار',
  '$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC',false),
 ('00000000-0000-4000-8500-000000000008','e2e_custom','e2e_custom','دور مخصص اختبار',
  '$2a$12$o5.Yl9T..QR1GmiWx3jYBOcdIjlRUowKHyRmN8iYl0GK/NXO5LOpC',false)
ON CONFLICT (id) DO UPDATE SET password_hash=EXCLUDED.password_hash,
  must_change_password=EXCLUDED.must_change_password,
  auth_version=app_user.auth_version+1;

-- Deliberately broad but unprotected: grant alone must never satisfy the
-- protected SYSTEM_MANAGER membership required by refund/operations.
INSERT INTO app_role(id,code,name_ar,description_ar,protected)
VALUES ('00000000-0000-4000-8800-000000000001','E2E_CUSTOM',
        'دور مخصص اختبار','صلاحيات مخصصة لا تمنح عضوية المدير',false)
ON CONFLICT (id) DO NOTHING;

INSERT INTO role_permission(id,role_id,permission_key)
VALUES
 ('00000000-0000-4000-8900-000000000001',
  '00000000-0000-4000-8800-000000000001','refunds.confirm'),
 ('00000000-0000-4000-8900-000000000002',
  '00000000-0000-4000-8800-000000000001','operations.read'),
 ('00000000-0000-4000-8900-000000000003',
  '00000000-0000-4000-8800-000000000001','settings.manage')
ON CONFLICT (role_id,permission_key) DO NOTHING;

-- Older disposable fixtures assigned the protected role to these two users.
-- Re-running the seed must converge to the sole e2e_manager assignment.
DELETE FROM user_role WHERE role_id='00000000-0000-4000-8100-000000000003'
  AND user_id IN ('00000000-0000-4000-8500-000000000006',
                  '00000000-0000-4000-8500-000000000007');

INSERT INTO user_role (id, user_id, role_id)
SELECT ('00000000-0000-4000-8600-' || lpad(x.assignment::text,12,'0'))::uuid,
       ('00000000-0000-4000-8500-' || lpad(x.person::text,12,'0'))::uuid,
       r.id
FROM (VALUES (1,1,'SYSTEM_MANAGER'),(2,2,'EMPLOYEE'),(3,3,'CASHIER'),
             (4,4,'TECHNICIAN'),(5,5,'EMPLOYEE'),
             (7,6,'EMPLOYEE'),(9,7,'CASHIER'),
             (10,8,'E2E_CUSTOM')) x(assignment,person,code)
JOIN app_role r ON r.code=x.code
ON CONFLICT (user_id,role_id) DO NOTHING;

-- TEST-ONLY active price for the preview screen; never a live catalog seed or recommendation.
INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active)
VALUES ('00000000-0000-4000-8700-000000000001','صنف معاينة اختبار',
        '00000000-0000-4000-8000-000000000001','PRODUCT','قطعة',115.00,true)
ON CONFLICT (id) DO UPDATE SET name_ar=EXCLUDED.name_ar,
  gross_price=EXCLUDED.gross_price,active=true;

-- A second test-only item proves independent multi-line selection in the editor.
INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active)
VALUES ('00000000-0000-4000-8700-000000000002','خدمة تصميم اختبار',
        '00000000-0000-4000-8000-000000000001','SERVICE','خدمة',46.00,true)
ON CONFLICT (id) DO UPDATE SET name_ar=EXCLUDED.name_ar,
  gross_price=EXCLUDED.gross_price,active=true;

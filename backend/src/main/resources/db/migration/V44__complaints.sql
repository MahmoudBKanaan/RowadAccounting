CREATE TABLE complaint (
    id UUID PRIMARY KEY,
    submitted_by UUID NOT NULL REFERENCES app_user(id) ON DELETE RESTRICT,
    anonymous BOOLEAN NOT NULL,
    type_code VARCHAR(32) NOT NULL CHECK (type_code IN (
        'ORDER_SERVICE','PRINT_QUALITY','DESIGN','DELAY','BILLING',
        'PAYMENT','DELIVERY_INSTALLATION','STAFF_CONDUCT','SYSTEM','OTHER')),
    title VARCHAR(200) NOT NULL CHECK (btrim(title) <> ''),
    body VARCHAR(5000) NOT NULL CHECK (btrim(body) <> ''),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (id,submitted_by)
);
CREATE INDEX complaint_created_idx ON complaint(created_at DESC,id DESC);

CREATE TABLE complaint_attachment (
    complaint_id UUID NOT NULL,
    file_id UUID NOT NULL UNIQUE,
    submitted_by UUID NOT NULL,
    position SMALLINT NOT NULL CHECK (position BETWEEN 1 AND 10),
    PRIMARY KEY (complaint_id,file_id),
    UNIQUE (complaint_id,position),
    FOREIGN KEY (complaint_id,submitted_by) REFERENCES complaint(id,submitted_by) ON DELETE RESTRICT,
    FOREIGN KEY (file_id,submitted_by) REFERENCES file_object(id,uploader_id) ON DELETE RESTRICT
);

INSERT INTO permission(id,permission_key,name_ar,description_ar,protected_scope)
VALUES ('1d22787b-2ebf-4e51-9ea0-f50cf6760144','complaints.read',
        'عرض الشكاوى','عرض الشكاوى ومرفقاتها المقدمة لمدير النظام',true);
INSERT INTO role_permission(id,role_id,permission_key)
SELECT '1624b173-ef2d-4705-9cf1-92437de0d545',id,'complaints.read'
FROM app_role WHERE code='SYSTEM_MANAGER' AND protected=true;

GRANT SELECT,INSERT ON complaint,complaint_attachment TO rowad_runtime;

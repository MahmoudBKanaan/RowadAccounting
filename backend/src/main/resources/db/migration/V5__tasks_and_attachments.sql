-- V004 has the same numeric version as the existing finance migration V4.
-- Tasks are independent of orders and have their own I001 display sequence.
CREATE SEQUENCE task_number_seq AS BIGINT INCREMENT BY 1 MINVALUE 1
    MAXVALUE 99999999 START WITH 1 NO CYCLE CACHE 1;

CREATE TABLE production_task (
    id UUID PRIMARY KEY,
    number_value BIGINT NOT NULL UNIQUE CHECK (number_value BETWEEN 1 AND 99999999),
    display_number VARCHAR(10) GENERATED ALWAYS AS
        ('T-' || lpad(number_value::text, 8, '0')) STORED UNIQUE,
    created_by UUID NOT NULL REFERENCES app_user(id) ON DELETE RESTRICT,
    title VARCHAR(200) NOT NULL CHECK (btrim(title) <> ''),
    description VARCHAR(5000),
    conditions VARCHAR(2000),
    status VARCHAR(11) NOT NULL DEFAULT 'CREATED'
        CHECK (status IN ('CREATED', 'IN_PROGRESS', 'COMPLETED', 'FAILED')),
    assigned_technician_id UUID REFERENCES app_user(id) ON DELETE RESTRICT,
    started_at TIMESTAMPTZ,
    ended_at TIMESTAMPTZ,
    failure_reason VARCHAR(2000),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    CONSTRAINT production_task_identity_creator UNIQUE (id, created_by),
    CONSTRAINT production_task_optional_text CHECK (
        (description IS NULL OR btrim(description) <> '') AND
        (conditions IS NULL OR btrim(conditions) <> '')
    ),
    CONSTRAINT production_task_lifecycle CHECK (
        (status = 'CREATED' AND assigned_technician_id IS NULL AND
         started_at IS NULL AND ended_at IS NULL AND failure_reason IS NULL) OR
        (status = 'IN_PROGRESS' AND assigned_technician_id IS NOT NULL AND
         started_at IS NOT NULL AND ended_at IS NULL AND failure_reason IS NULL) OR
        (status = 'COMPLETED' AND assigned_technician_id IS NOT NULL AND
         started_at IS NOT NULL AND ended_at IS NOT NULL AND failure_reason IS NULL) OR
        (status = 'FAILED' AND assigned_technician_id IS NOT NULL AND
         started_at IS NOT NULL AND ended_at IS NOT NULL AND
         failure_reason IS NOT NULL AND btrim(failure_reason) <> '')
    ),
    CONSTRAINT production_task_time_order CHECK (
        updated_at >= created_at AND
        (started_at IS NULL OR started_at >= created_at) AND
        (ended_at IS NULL OR ended_at >= started_at)
    )
);
CREATE INDEX production_task_state_created_idx ON production_task(status, created_at, id);
CREATE INDEX production_task_creator_created_idx ON production_task(created_by, created_at, id);
CREATE INDEX production_task_assignee_state_idx ON production_task(assigned_technician_id, status);
CREATE INDEX production_task_ended_at_idx ON production_task(ended_at);

-- Configurable live definitions; task rows retain their original Arabic label.
CREATE TABLE application_option (
    code VARCHAR(32) PRIMARY KEY CHECK (code ~ '^[A-Z][A-Z0-9_]*$'),
    name_ar VARCHAR(200) NOT NULL CHECK (btrim(name_ar) <> ''),
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0)
);
INSERT INTO application_option (code, name_ar) VALUES
    ('CLEAR_ACRYLIC', 'تطبيق على أكريليك شفاف'),
    ('METAL_BOARD', 'تطبيق على لوح معدني'),
    ('CUSTOMER_WALL', 'تطبيق على جدار في موقع العميل'),
    ('VINYL_BOARD', 'تطبيق على لوح فينيل'),
    ('FOREX', 'تطبيق على فوركس'),
    ('WHITE_ACRYLIC', 'تطبيق على أكريليك أبيض'),
    ('BLACK_ACRYLIC', 'تطبيق على أكريليك أسود');

CREATE TABLE task_application_option (
    task_id UUID NOT NULL REFERENCES production_task(id) ON DELETE CASCADE,
    option_code VARCHAR(32) NOT NULL REFERENCES application_option(code)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    label_snapshot VARCHAR(200) NOT NULL CHECK (btrim(label_snapshot) <> ''),
    PRIMARY KEY (task_id, option_code)
);
CREATE INDEX task_application_option_code_idx ON task_application_option(option_code, task_id);

CREATE FUNCTION guard_application_option_code() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.code IS DISTINCT FROM OLD.code THEN
        RAISE EXCEPTION 'Application option code is immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER application_option_code_immutable BEFORE UPDATE ON application_option
    FOR EACH ROW EXECUTE FUNCTION guard_application_option_code();

-- Only finalized, verified file metadata is admitted here. The actual blob
-- lives under the host upload directory, never in PostgreSQL or the web root.
CREATE TABLE file_object (
    id UUID PRIMARY KEY,
    storage_key UUID NOT NULL UNIQUE,
    original_name VARCHAR(255) NOT NULL CHECK (
        btrim(original_name) <> '' AND position('/' in original_name) = 0 AND
        position(chr(92) in original_name) = 0
    ),
    byte_size BIGINT NOT NULL CHECK (byte_size BETWEEN 1 AND 100000000),
    mime_classification VARCHAR(127) NOT NULL CHECK (btrim(mime_classification) <> ''),
    sha256 VARCHAR(64) NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    uploader_id UUID NOT NULL REFERENCES app_user(id) ON DELETE RESTRICT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    verified_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT file_object_verified_time CHECK (verified_at >= created_at),
    CONSTRAINT file_object_identity_uploader UNIQUE (id, uploader_id)
);
CREATE INDEX file_object_uploader_idx ON file_object(uploader_id, created_at);

CREATE TABLE task_attachment (
    task_id UUID NOT NULL,
    file_id UUID NOT NULL,
    attached_by UUID NOT NULL,
    kind VARCHAR(6) NOT NULL CHECK (kind IN ('DESIGN', 'MOCKUP')),
    position SMALLINT NOT NULL CHECK (position BETWEEN 1 AND 10),
    attached_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (task_id, file_id),
    CONSTRAINT task_attachment_position UNIQUE (task_id, position),
    CONSTRAINT task_attachment_task_creator_fk FOREIGN KEY (task_id, attached_by)
        REFERENCES production_task(id, created_by) ON DELETE CASCADE,
    CONSTRAINT task_attachment_file_uploader_fk FOREIGN KEY (file_id, attached_by)
        REFERENCES file_object(id, uploader_id) ON DELETE RESTRICT
);
CREATE INDEX task_attachment_file_idx ON task_attachment(file_id);

-- This row tracks an in-flight or verified upload, not a task attachment.
-- A verified row points to a finalized file_object of the same uploader.
CREATE TABLE temporary_upload (
    id UUID PRIMARY KEY,
    token UUID NOT NULL UNIQUE,
    uploader_id UUID NOT NULL REFERENCES app_user(id) ON DELETE RESTRICT,
    storage_key UUID NOT NULL UNIQUE,
    state VARCHAR(8) NOT NULL DEFAULT 'STAGING'
        CHECK (state IN ('STAGING', 'VERIFIED', 'CONSUMED', 'FAILED', 'EXPIRED')),
    byte_size BIGINT CHECK (byte_size IS NULL OR byte_size BETWEEN 1 AND 100000000),
    file_id UUID UNIQUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMPTZ NOT NULL DEFAULT (CURRENT_TIMESTAMP + INTERVAL '24 hours'),
    CONSTRAINT temporary_upload_expiry CHECK (expires_at > created_at),
    CONSTRAINT temporary_upload_file_state CHECK (
        (state IN ('STAGING', 'FAILED', 'EXPIRED') AND file_id IS NULL) OR
        (state IN ('VERIFIED', 'CONSUMED') AND file_id IS NOT NULL AND byte_size IS NOT NULL)
    ),
    CONSTRAINT temporary_upload_file_uploader_fk FOREIGN KEY (file_id, uploader_id)
        REFERENCES file_object(id, uploader_id) ON DELETE RESTRICT
);
CREATE INDEX temporary_upload_owner_state_idx ON temporary_upload(uploader_id, state, expires_at);
CREATE INDEX temporary_upload_expiry_idx ON temporary_upload(expires_at);

CREATE FUNCTION guard_task_transition() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.status <> 'CREATED' THEN
            RAISE EXCEPTION 'Started tasks cannot be deleted' USING ERRCODE = '23514';
        END IF;
        RETURN OLD;
    END IF;
    IF NEW.id IS DISTINCT FROM OLD.id OR
       NEW.number_value IS DISTINCT FROM OLD.number_value OR
       NEW.created_by IS DISTINCT FROM OLD.created_by OR
       NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'Task identity and creator are immutable' USING ERRCODE = '23514';
    END IF;
    IF (OLD.status <> 'CREATED' OR NEW.status <> 'CREATED') AND
       (NEW.title IS DISTINCT FROM OLD.title OR
        NEW.description IS DISTINCT FROM OLD.description OR
        NEW.conditions IS DISTINCT FROM OLD.conditions) THEN
        RAISE EXCEPTION 'Claim or started task cannot rewrite specifications'
            USING ERRCODE = '23514';
    END IF;
    IF OLD.status <> 'CREATED' AND
       (NEW.assigned_technician_id IS DISTINCT FROM OLD.assigned_technician_id OR
        NEW.started_at IS DISTINCT FROM OLD.started_at) THEN
        RAISE EXCEPTION 'Started task content and assignment are immutable' USING ERRCODE = '23514';
    END IF;
    IF NEW.status IS DISTINCT FROM OLD.status AND NOT (
        (OLD.status = 'CREATED' AND NEW.status = 'IN_PROGRESS') OR
        (OLD.status = 'IN_PROGRESS' AND NEW.status IN ('COMPLETED', 'FAILED'))
    ) THEN
        RAISE EXCEPTION 'Invalid task state transition' USING ERRCODE = '23514';
    END IF;
    IF OLD.status IN ('COMPLETED', 'FAILED') THEN
        RAISE EXCEPTION 'Closed tasks are immutable' USING ERRCODE = '23514';
    END IF;
    IF OLD.status = 'IN_PROGRESS' AND NEW.status = 'IN_PROGRESS' AND
       (NEW.ended_at IS DISTINCT FROM OLD.ended_at OR
        NEW.failure_reason IS DISTINCT FROM OLD.failure_reason) THEN
        RAISE EXCEPTION 'Task outcome requires a terminal transition' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER production_task_transition_guard BEFORE UPDATE OR DELETE ON production_task
    FOR EACH ROW EXECUTE FUNCTION guard_task_transition();

CREATE FUNCTION guard_task_child_change() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
DECLARE
    parent_status VARCHAR(11);
    target_id UUID;
    current_label VARCHAR(200);
    option_active BOOLEAN;
BEGIN
    target_id := CASE WHEN TG_OP = 'DELETE' THEN OLD.task_id ELSE NEW.task_id END;
    SELECT status INTO parent_status FROM production_task WHERE id = target_id;
    IF FOUND AND parent_status <> 'CREATED' THEN
        RAISE EXCEPTION 'Started task options and attachments are immutable'
            USING ERRCODE = '23514';
    END IF;
    IF TG_TABLE_NAME = 'task_application_option' AND TG_OP = 'INSERT' THEN
        SELECT name_ar, active INTO current_label, option_active
        FROM application_option WHERE code = NEW.option_code;
        IF NOT FOUND OR NOT option_active OR
           NEW.label_snapshot IS DISTINCT FROM current_label THEN
            RAISE EXCEPTION 'Task option must copy an active current Arabic label'
                USING ERRCODE = '23514';
        END IF;
    END IF;
    IF TG_OP = 'UPDATE' THEN
        RAISE EXCEPTION 'Replace task options or attachments with delete and insert'
            USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER task_option_guard BEFORE INSERT OR UPDATE OR DELETE ON task_application_option
    FOR EACH ROW EXECUTE FUNCTION guard_task_child_change();
CREATE TRIGGER task_attachment_guard BEFORE INSERT OR UPDATE OR DELETE ON task_attachment
    FOR EACH ROW EXECUTE FUNCTION guard_task_child_change();

CREATE FUNCTION reject_file_object_update() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Verified file metadata is immutable' USING ERRCODE = '23514';
END;
$$;
CREATE TRIGGER file_object_immutable BEFORE UPDATE ON file_object
    FOR EACH ROW EXECUTE FUNCTION reject_file_object_update();

CREATE FUNCTION assert_task_has_design() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
DECLARE
    target_id UUID;
BEGIN
    IF TG_TABLE_NAME = 'production_task' THEN
        target_id := NEW.id;
    ELSIF TG_OP = 'DELETE' THEN
        target_id := OLD.task_id;
    ELSE
        target_id := NEW.task_id;
    END IF;
    IF EXISTS (SELECT 1 FROM production_task WHERE id = target_id) AND
       NOT EXISTS (SELECT 1 FROM task_attachment
                   WHERE task_id = target_id AND kind = 'DESIGN') THEN
        RAISE EXCEPTION 'Task requires at least one verified design attachment'
            USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER production_task_design_required
    AFTER INSERT OR UPDATE ON production_task DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION assert_task_has_design();
CREATE CONSTRAINT TRIGGER task_attachment_design_required
    AFTER INSERT OR UPDATE OR DELETE ON task_attachment DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION assert_task_has_design();

GRANT SELECT, INSERT, UPDATE, DELETE ON production_task, task_application_option,
    task_attachment, temporary_upload TO rowad_runtime;
GRANT SELECT ON application_option TO rowad_runtime;
GRANT UPDATE (name_ar, active, updated_at, version) ON application_option TO rowad_runtime;
GRANT SELECT, INSERT, DELETE ON file_object TO rowad_runtime;
GRANT USAGE ON SEQUENCE task_number_seq TO rowad_runtime;

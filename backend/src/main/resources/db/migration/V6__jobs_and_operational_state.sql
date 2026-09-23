-- V005 collides with the already applied numeric version 5. Operational
-- coordination is internal; these rows are not a user-visible audit history.

CREATE TABLE domain_event (
    event_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_type VARCHAR(80) NOT NULL CHECK (event_type ~ '^[A-Z][A-Z0-9_.]*$'),
    entity_id UUID NOT NULL,
    entity_version BIGINT NOT NULL CHECK (entity_version >= 0),
    owner_user_id UUID REFERENCES app_user(id) ON DELETE RESTRICT,
    recipient_scope VARCHAR(5) NOT NULL CHECK (recipient_scope IN ('OWNER', 'USER', 'ROLE')),
    recipient_user_id UUID REFERENCES app_user(id) ON DELETE RESTRICT,
    recipient_role_id UUID REFERENCES app_role(id) ON DELETE RESTRICT,
    payload JSONB NOT NULL DEFAULT '{}'::jsonb
        CHECK (jsonb_typeof(payload) = 'object' AND octet_length(payload::text) <= 1024),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT domain_event_recipient_shape CHECK (
        (recipient_scope = 'OWNER' AND owner_user_id IS NOT NULL AND
         recipient_user_id IS NULL AND recipient_role_id IS NULL) OR
        (recipient_scope = 'USER' AND recipient_user_id IS NOT NULL AND
         recipient_role_id IS NULL) OR
        (recipient_scope = 'ROLE' AND recipient_role_id IS NOT NULL AND
         recipient_user_id IS NULL)
    )
);
CREATE INDEX domain_event_owner_replay_idx ON domain_event(owner_user_id, event_id)
    WHERE recipient_scope = 'OWNER';
CREATE INDEX domain_event_user_replay_idx ON domain_event(recipient_user_id, event_id)
    WHERE recipient_scope = 'USER';
CREATE INDEX domain_event_role_replay_idx ON domain_event(recipient_role_id, event_id)
    WHERE recipient_scope = 'ROLE';
CREATE INDEX domain_event_created_at_idx ON domain_event(created_at, event_id);

CREATE TABLE document_job (
    id UUID PRIMARY KEY,
    invoice_id UUID UNIQUE REFERENCES invoice(id) ON DELETE RESTRICT,
    receipt_id UUID UNIQUE REFERENCES receipt(id) ON DELETE RESTRICT,
    state VARCHAR(9) NOT NULL DEFAULT 'PENDING'
        CHECK (state IN ('PENDING', 'RUNNING', 'RETRY', 'SUCCEEDED', 'FAILED')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    claimed_at TIMESTAMPTZ,
    claim_token UUID UNIQUE,
    lease_expires_at TIMESTAMPTZ,
    worker_id VARCHAR(64),
    last_error_code VARCHAR(100),
    completed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    CONSTRAINT document_job_one_target CHECK ((invoice_id IS NULL) <> (receipt_id IS NULL)),
    CONSTRAINT document_job_timing CHECK (updated_at >= created_at AND
        (claimed_at IS NULL OR claimed_at >= created_at) AND
        (completed_at IS NULL OR completed_at >= created_at)),
    CONSTRAINT document_job_state_shape CHECK (
        (state IN ('PENDING', 'RETRY') AND next_attempt_at IS NOT NULL AND
         claim_token IS NULL AND lease_expires_at IS NULL AND worker_id IS NULL AND
         completed_at IS NULL) OR
        (state = 'RUNNING' AND next_attempt_at IS NULL AND attempts > 0 AND
         claimed_at IS NOT NULL AND claim_token IS NOT NULL AND
         lease_expires_at IS NOT NULL AND lease_expires_at > claimed_at AND
         worker_id IS NOT NULL AND
         btrim(worker_id) <> '' AND completed_at IS NULL) OR
        (state IN ('SUCCEEDED', 'FAILED') AND next_attempt_at IS NULL AND
         claim_token IS NULL AND lease_expires_at IS NULL AND worker_id IS NULL AND
         completed_at IS NOT NULL)
    )
);
CREATE INDEX document_job_due_idx ON document_job(next_attempt_at, id)
    WHERE state IN ('PENDING', 'RETRY');
CREATE INDEX document_job_lease_idx ON document_job(lease_expires_at, id)
    WHERE state = 'RUNNING';

CREATE FUNCTION guard_document_job_target() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id IS DISTINCT FROM OLD.id OR NEW.invoice_id IS DISTINCT FROM OLD.invoice_id OR
       NEW.receipt_id IS DISTINCT FROM OLD.receipt_id OR
       NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'Document job target is immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER document_job_target_immutable BEFORE UPDATE ON document_job
    FOR EACH ROW EXECUTE FUNCTION guard_document_job_target();

CREATE TABLE report_job (
    id UUID PRIMARY KEY,
    requester_id UUID NOT NULL REFERENCES app_user(id) ON DELETE RESTRICT,
    report_type VARCHAR(36) NOT NULL CHECK (report_type IN (
        'ORDER_REGISTER', 'CURRENT_FINANCIAL_POSITION', 'PAYMENT_REFUND_ACTIVITY',
        'SALES_BY_EMPLOYEE', 'PRODUCTS_AND_SERVICES', 'INTERNAL_VAT_SUMMARY',
        'TASK_OVERVIEW', 'TECHNICIAN_ACTIVITY')),
    filters_json JSONB NOT NULL CHECK (
        jsonb_typeof(filters_json) = 'object' AND octet_length(filters_json::text) <= 16384),
    as_of TIMESTAMPTZ NOT NULL,
    state VARCHAR(9) NOT NULL DEFAULT 'PENDING'
        CHECK (state IN ('PENDING', 'RUNNING', 'RETRY', 'READY', 'FAILED', 'EXPIRED')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    progress_pct SMALLINT NOT NULL DEFAULT 0 CHECK (progress_pct BETWEEN 0 AND 100),
    next_attempt_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    claimed_at TIMESTAMPTZ,
    claim_token UUID UNIQUE,
    lease_expires_at TIMESTAMPTZ,
    worker_id VARCHAR(64),
    last_error_code VARCHAR(100),
    result_storage_key UUID UNIQUE,
    result_sha256 VARCHAR(64) CHECK (
        result_sha256 IS NULL OR result_sha256 ~ '^[0-9a-f]{64}$'),
    result_byte_size BIGINT CHECK (result_byte_size IS NULL OR result_byte_size > 0),
    result_part_count INTEGER CHECK (result_part_count IS NULL OR result_part_count > 0),
    result_media_type VARCHAR(32) CHECK (
        result_media_type IS NULL OR result_media_type IN ('application/pdf', 'application/zip')),
    completed_at TIMESTAMPTZ,
    expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    CONSTRAINT report_job_time_order CHECK (updated_at >= created_at AND as_of <= created_at AND
        (claimed_at IS NULL OR claimed_at >= created_at) AND
        (completed_at IS NULL OR completed_at >= created_at)),
    CONSTRAINT report_job_result_shape CHECK (
        (state = 'READY' AND progress_pct = 100 AND
         result_storage_key IS NOT NULL AND result_sha256 IS NOT NULL AND
         result_byte_size IS NOT NULL AND result_part_count IS NOT NULL AND
         result_media_type IS NOT NULL AND completed_at IS NOT NULL AND
         expires_at IS NOT NULL AND expires_at = completed_at + INTERVAL '24 hours') OR
        (state <> 'READY' AND result_storage_key IS NULL AND result_sha256 IS NULL AND
         result_byte_size IS NULL AND result_part_count IS NULL AND
         result_media_type IS NULL AND expires_at IS NULL)
    ),
    CONSTRAINT report_job_state_shape CHECK (
        (state IN ('PENDING', 'RETRY') AND next_attempt_at IS NOT NULL AND
         claim_token IS NULL AND lease_expires_at IS NULL AND worker_id IS NULL AND
         completed_at IS NULL) OR
        (state = 'RUNNING' AND next_attempt_at IS NULL AND attempts > 0 AND
         claimed_at IS NOT NULL AND claim_token IS NOT NULL AND
         lease_expires_at IS NOT NULL AND lease_expires_at > claimed_at AND
         worker_id IS NOT NULL AND
         btrim(worker_id) <> '' AND completed_at IS NULL) OR
        (state IN ('READY', 'FAILED') AND next_attempt_at IS NULL AND
         claim_token IS NULL AND lease_expires_at IS NULL AND worker_id IS NULL AND
         completed_at IS NOT NULL) OR
        (state = 'EXPIRED' AND next_attempt_at IS NULL AND
         claim_token IS NULL AND lease_expires_at IS NULL AND worker_id IS NULL AND
         completed_at IS NOT NULL)
    )
);
CREATE INDEX report_job_requester_created_idx ON report_job(requester_id, created_at DESC, id);
CREATE INDEX report_job_due_idx ON report_job(next_attempt_at, id)
    WHERE state IN ('PENDING', 'RETRY');
CREATE INDEX report_job_lease_idx ON report_job(lease_expires_at, id)
    WHERE state = 'RUNNING';
CREATE INDEX report_job_expiry_idx ON report_job(expires_at, id)
    WHERE state = 'READY';

CREATE FUNCTION guard_report_job_request() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id IS DISTINCT FROM OLD.id OR
       NEW.requester_id IS DISTINCT FROM OLD.requester_id OR
       NEW.report_type IS DISTINCT FROM OLD.report_type OR
       NEW.filters_json IS DISTINCT FROM OLD.filters_json OR
       NEW.as_of IS DISTINCT FROM OLD.as_of OR
       NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'Report requester, type, filters and as-of are immutable'
            USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER report_job_request_immutable BEFORE UPDATE ON report_job
    FOR EACH ROW EXECUTE FUNCTION guard_report_job_request();

-- Expired/stale leases remain blocking. Only a controlled recovery may clear
-- an active phase after confirming that no backup process is still reading.
CREATE TABLE maintenance_state (
    singleton_id SMALLINT PRIMARY KEY DEFAULT 1 CHECK (singleton_id = 1),
    phase VARCHAR(12) NOT NULL DEFAULT 'IDLE' CHECK (phase IN (
        'IDLE', 'PREPARING', 'QUIESCED', 'SNAPSHOTTING', 'VERIFYING', 'RECOVERY')),
    business_writes_blocked BOOLEAN NOT NULL DEFAULT FALSE,
    lease_token UUID,
    owner_id VARCHAR(128),
    heartbeat_at TIMESTAMPTZ,
    lease_expires_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    CONSTRAINT maintenance_state_lease_shape CHECK (
        (phase = 'IDLE' AND NOT business_writes_blocked AND
         lease_token IS NULL AND owner_id IS NULL AND heartbeat_at IS NULL AND
         lease_expires_at IS NULL) OR
        (phase <> 'IDLE' AND business_writes_blocked AND
         lease_token IS NOT NULL AND owner_id IS NOT NULL AND btrim(owner_id) <> '' AND
         heartbeat_at IS NOT NULL AND lease_expires_at IS NOT NULL AND
         lease_expires_at > heartbeat_at)
    )
);
INSERT INTO maintenance_state (singleton_id) VALUES (1);

CREATE TABLE idempotency_record (
    id UUID PRIMARY KEY,
    actor_user_id UUID NOT NULL REFERENCES app_user(id) ON DELETE RESTRICT,
    operation VARCHAR(64) NOT NULL CHECK (operation ~ '^[a-z][a-z0-9.]*$'),
    idempotency_key VARCHAR(128) NOT NULL CHECK (btrim(idempotency_key) <> ''),
    request_hash VARCHAR(64) NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    state VARCHAR(11) NOT NULL DEFAULT 'IN_PROGRESS'
        CHECK (state IN ('IN_PROGRESS', 'COMPLETED')),
    resource_id UUID,
    result_code SMALLINT CHECK (result_code IS NULL OR result_code BETWEEN 200 AND 599),
    result_location VARCHAR(255),
    response_body JSONB,
    completed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMPTZ NOT NULL DEFAULT (CURRENT_TIMESTAMP + INTERVAL '24 hours'),
    CONSTRAINT idempotency_actor_operation_key UNIQUE
        (actor_user_id, operation, idempotency_key),
    CONSTRAINT idempotency_minimum_retention CHECK (
        expires_at >= created_at + INTERVAL '24 hours'),
    CONSTRAINT idempotency_completion_shape CHECK (
        (state = 'IN_PROGRESS' AND resource_id IS NULL AND result_code IS NULL AND
         result_location IS NULL AND response_body IS NULL AND completed_at IS NULL) OR
        (state = 'COMPLETED' AND result_code IS NOT NULL AND completed_at IS NOT NULL AND
         completed_at >= created_at AND
         (result_location IS NULL OR btrim(result_location) <> ''))
    )
);
CREATE INDEX idempotency_expiry_idx ON idempotency_record(expires_at, id);
CREATE INDEX idempotency_actor_created_idx ON idempotency_record(actor_user_id, created_at DESC);

CREATE FUNCTION guard_idempotency_request() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id IS DISTINCT FROM OLD.id OR
       NEW.actor_user_id IS DISTINCT FROM OLD.actor_user_id OR
       NEW.operation IS DISTINCT FROM OLD.operation OR
       NEW.idempotency_key IS DISTINCT FROM OLD.idempotency_key OR
       NEW.request_hash IS DISTINCT FROM OLD.request_hash OR
       NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'Idempotency request identity and hash are immutable'
            USING ERRCODE = '23514';
    END IF;
    IF OLD.state = 'COMPLETED' AND NEW IS DISTINCT FROM OLD THEN
        RAISE EXCEPTION 'Completed idempotency response is immutable'
            USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER idempotency_request_immutable BEFORE UPDATE ON idempotency_record
    FOR EACH ROW EXECUTE FUNCTION guard_idempotency_request();

GRANT SELECT, INSERT, DELETE ON domain_event TO rowad_runtime;
GRANT USAGE ON SEQUENCE domain_event_event_id_seq TO rowad_runtime;
GRANT SELECT, INSERT, UPDATE ON document_job TO rowad_runtime;
GRANT SELECT, INSERT, UPDATE, DELETE ON report_job, idempotency_record TO rowad_runtime;
GRANT SELECT, UPDATE ON maintenance_state TO rowad_runtime;

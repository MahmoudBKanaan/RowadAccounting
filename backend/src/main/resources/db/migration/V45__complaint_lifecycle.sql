ALTER TABLE complaint
    ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING','ACCEPTED','REJECTED')),
    ADD COLUMN decision_reply VARCHAR(2000),
    ADD COLUMN decided_by UUID REFERENCES app_user(id) ON DELETE RESTRICT,
    ADD COLUMN decided_at TIMESTAMPTZ,
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0,
    ADD CONSTRAINT complaint_decision_complete CHECK (
        (status = 'PENDING' AND decision_reply IS NULL AND decided_by IS NULL AND decided_at IS NULL)
        OR (status IN ('ACCEPTED','REJECTED') AND decision_reply IS NOT NULL
            AND btrim(decision_reply) <> ''
            AND decided_by IS NOT NULL AND decided_at IS NOT NULL));

CREATE INDEX complaint_status_created_idx ON complaint(status,created_at DESC,id DESC);
CREATE INDEX complaint_creator_created_idx ON complaint(submitted_by,created_at DESC,id DESC);

GRANT UPDATE ON complaint TO rowad_runtime;

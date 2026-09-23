-- Export input is a bounded, disposable copy of one report read snapshot.
-- It is not an order/task history table and is never used by screen queries.
CREATE TABLE report_job_dataset (
    job_id UUID PRIMARY KEY REFERENCES report_job(id) ON DELETE CASCADE,
    manifest_json JSONB NOT NULL CHECK (
        jsonb_typeof(manifest_json) = 'object' AND
        octet_length(manifest_json::text) <= 262144),
    row_count BIGINT NOT NULL CHECK (row_count BETWEEN 0 AND 100000),
    byte_count BIGINT NOT NULL CHECK (byte_count BETWEEN 0 AND 134217728),
    part_count INTEGER NOT NULL CHECK (part_count BETWEEN 0 AND 1000),
    discard_after TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT report_job_dataset_lifetime CHECK (
        discard_after = created_at + INTERVAL '24 hours')
);

CREATE TABLE report_job_dataset_part (
    job_id UUID NOT NULL REFERENCES report_job_dataset(job_id) ON DELETE CASCADE,
    part_number INTEGER NOT NULL CHECK (part_number BETWEEN 0 AND 999),
    rows_json JSONB NOT NULL CHECK (
        jsonb_typeof(rows_json) = 'array' AND
        octet_length(rows_json::text) <= 1048576),
    row_count SMALLINT NOT NULL CHECK (row_count BETWEEN 1 AND 100),
    PRIMARY KEY (job_id, part_number)
);

CREATE INDEX report_job_dataset_discard_idx
    ON report_job_dataset(discard_after, job_id);

GRANT SELECT, INSERT, UPDATE, DELETE ON report_job_dataset, report_job_dataset_part
    TO rowad_runtime;

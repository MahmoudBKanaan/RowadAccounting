ALTER TABLE temporary_upload DROP CONSTRAINT temporary_upload_state_check;
ALTER TABLE temporary_upload ADD CONSTRAINT temporary_upload_state_check
    CHECK (state IN ('STAGING', 'STAGED', 'VERIFIED', 'CONSUMED', 'FAILED', 'EXPIRED'));
ALTER TABLE temporary_upload DROP CONSTRAINT temporary_upload_file_state;
ALTER TABLE temporary_upload ADD CONSTRAINT temporary_upload_file_state CHECK (
    (state IN ('STAGING', 'STAGED', 'FAILED', 'EXPIRED') AND file_id IS NULL) OR
    (state IN ('VERIFIED', 'CONSUMED') AND file_id IS NOT NULL AND byte_size IS NOT NULL)
);
ALTER TABLE temporary_upload ADD CONSTRAINT temporary_upload_staged_size CHECK (
    state <> 'STAGED' OR byte_size IS NOT NULL
);

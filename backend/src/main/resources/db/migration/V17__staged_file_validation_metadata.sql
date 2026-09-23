-- Validated staged files retain the safe display name, detected class and
-- incremental digest for later immutable file_object finalization.
ALTER TABLE temporary_upload
    ADD COLUMN original_name VARCHAR(255),
    ADD COLUMN mime_classification VARCHAR(127),
    ADD COLUMN sha256 VARCHAR(64);
ALTER TABLE temporary_upload ADD CONSTRAINT temporary_upload_sha256_shape
    CHECK (sha256 IS NULL OR sha256 ~ '^[0-9a-f]{64}$');

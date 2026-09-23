-- Persist a distinct final key before moving bytes so an interrupted
-- finalization can validate the orphan and commit its reference on retry.
ALTER TABLE temporary_upload ADD COLUMN final_storage_key UUID UNIQUE;

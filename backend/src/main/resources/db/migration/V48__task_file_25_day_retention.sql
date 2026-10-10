-- Lifetime is 600 elapsed hours from upload, never renewed by binding or task edits.
-- Keep immutable attachment metadata after purging bytes, including on closed tasks.
ALTER TABLE file_object ADD COLUMN uploaded_at TIMESTAMPTZ;
ALTER TABLE file_object ADD COLUMN task_expires_at TIMESTAMPTZ;
ALTER TABLE file_object ADD COLUMN purged_at TIMESTAMPTZ;
DROP TRIGGER file_object_immutable ON file_object;
UPDATE file_object f SET uploaded_at = COALESCE(
    (SELECT t.created_at FROM temporary_upload t WHERE t.file_id=f.id), f.created_at);
UPDATE file_object f SET task_expires_at=uploaded_at + INTERVAL '600 hours'
 WHERE EXISTS (SELECT 1 FROM task_attachment a WHERE a.file_id=f.id);
ALTER TABLE file_object ALTER COLUMN uploaded_at SET NOT NULL;
-- Direct inserts used by maintenance/tests retain the original metadata timestamp.
CREATE FUNCTION initialize_file_upload_time() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    NEW.uploaded_at := COALESCE(NEW.uploaded_at, NEW.created_at);
    IF NEW.uploaded_at > NEW.created_at OR NEW.task_expires_at IS NOT NULL OR NEW.purged_at IS NOT NULL THEN
        RAISE EXCEPTION 'Invalid initial file lifetime' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END; $$;
CREATE TRIGGER file_upload_time_initial BEFORE INSERT ON file_object
 FOR EACH ROW EXECUTE FUNCTION initialize_file_upload_time();
ALTER TABLE file_object ADD CONSTRAINT file_task_lifetime CHECK (
    uploaded_at <= created_at AND
    (task_expires_at IS NULL OR task_expires_at = uploaded_at + INTERVAL '600 hours') AND
    (purged_at IS NULL OR (task_expires_at IS NOT NULL AND purged_at >= task_expires_at)));
CREATE INDEX file_task_expiry_idx ON file_object(task_expires_at,id)
 WHERE task_expires_at IS NOT NULL AND purged_at IS NULL;
CREATE OR REPLACE FUNCTION reject_file_object_update() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF to_jsonb(NEW) = to_jsonb(OLD) OR
       (to_jsonb(NEW) - ARRAY['task_expires_at','purged_at']) IS DISTINCT FROM
       (to_jsonb(OLD) - ARRAY['task_expires_at','purged_at']) OR
       (NEW.task_expires_at IS DISTINCT FROM OLD.task_expires_at AND
        (OLD.task_expires_at IS NOT NULL OR NEW.task_expires_at IS NULL OR
         NEW.task_expires_at <> OLD.uploaded_at + INTERVAL '600 hours')) OR
       (NEW.purged_at IS DISTINCT FROM OLD.purged_at AND
        (OLD.purged_at IS NOT NULL OR NEW.purged_at IS NULL OR
         NEW.task_expires_at IS NULL OR clock_timestamp() < NEW.task_expires_at OR
         EXISTS (SELECT 1 FROM complaint_attachment a WHERE a.file_id=OLD.id))) THEN
        RAISE EXCEPTION 'Verified file metadata and lifetime are immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END; $$;
CREATE TRIGGER file_object_immutable BEFORE UPDATE ON file_object
 FOR EACH ROW EXECUTE FUNCTION reject_file_object_update();
CREATE FUNCTION enroll_task_file_lifetime() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE expires TIMESTAMPTZ; purged TIMESTAMPTZ;
BEGIN
    SELECT uploaded_at + INTERVAL '600 hours',purged_at INTO expires,purged
      FROM file_object WHERE id=NEW.file_id FOR UPDATE;
    IF expires <= clock_timestamp() OR purged IS NOT NULL THEN
        RAISE EXCEPTION 'Task file lifetime has expired; upload a new file' USING ERRCODE='23514';
    END IF;
    UPDATE file_object SET task_expires_at=expires
      WHERE id=NEW.file_id AND task_expires_at IS NULL;
    RETURN NEW;
END; $$;
CREATE TRIGGER task_file_lifetime BEFORE INSERT ON task_attachment
 FOR EACH ROW EXECUTE FUNCTION enroll_task_file_lifetime();
CREATE FUNCTION reject_purged_complaint_file() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE purged TIMESTAMPTZ;
BEGIN
    SELECT purged_at INTO purged FROM file_object WHERE id=NEW.file_id FOR UPDATE;
    IF purged IS NOT NULL THEN
        RAISE EXCEPTION 'Purged file cannot be attached' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END; $$;
CREATE TRIGGER complaint_file_not_purged BEFORE INSERT ON complaint_attachment
 FOR EACH ROW EXECUTE FUNCTION reject_purged_complaint_file();
GRANT UPDATE(task_expires_at,purged_at) ON file_object TO rowad_runtime;

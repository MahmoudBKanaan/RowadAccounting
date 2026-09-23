-- An explicit local command consumes this singleton once; normal startup never does.
ALTER TABLE app_user ADD COLUMN temporary_credential_expires_at TIMESTAMPTZ;
ALTER TABLE app_user ADD CONSTRAINT app_user_temporary_credential_shape
    CHECK (temporary_credential_expires_at IS NULL OR must_change_password);

CREATE TABLE manager_bootstrap (
    singleton_id SMALLINT PRIMARY KEY CHECK (singleton_id = 1),
    consumed_at TIMESTAMPTZ,
    manager_user_id UUID,
    CONSTRAINT manager_bootstrap_pair CHECK
        ((consumed_at IS NULL) = (manager_user_id IS NULL))
);

-- An upgrade with existing users is already configured: it cannot gain a new
-- initial-manager opportunity merely because this migration was installed.
INSERT INTO manager_bootstrap (singleton_id, consumed_at, manager_user_id)
SELECT 1, CASE WHEN COUNT(*) > 0 THEN clock_timestamp() END,
       CASE WHEN COUNT(*) > 0 THEN (array_agg(id ORDER BY created_at, id))[1] END
FROM app_user;

CREATE FUNCTION guard_manager_bootstrap() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.consumed_at IS NOT NULL OR NEW.singleton_id <> 1
       OR NEW.consumed_at IS NULL OR NEW.manager_user_id IS NULL THEN
        RAISE EXCEPTION 'Initial manager bootstrap is single-use' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER manager_bootstrap_single_use BEFORE UPDATE ON manager_bootstrap
    FOR EACH ROW EXECUTE FUNCTION guard_manager_bootstrap();

GRANT SELECT, UPDATE ON manager_bootstrap TO rowad_runtime;

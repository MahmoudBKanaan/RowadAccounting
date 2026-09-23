-- 03.08. V008 would collide with the already applied numeric V8.
-- V5 already owns the task lifecycle CHECK, time ordering, transition guard,
-- child immutability, verified-file references and deferred design rule.

-- The V5 transition trigger runs on UPDATE/DELETE. Without an INSERT guard,
-- direct SQL could create an otherwise well-shaped terminal or claimed task.
CREATE FUNCTION require_initial_created_task() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.status <> 'CREATED' THEN
        RAISE EXCEPTION 'A task must be created in CREATED state'
            USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER production_task_initial_state_guard
    BEFORE INSERT ON production_task
    FOR EACH ROW EXECUTE FUNCTION require_initial_created_task();

-- Version/time metadata cannot be rolled back. Once claimed, metadata-only
-- updates must not become a way to rewrite the task without a state change.
CREATE FUNCTION guard_task_metadata_update() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.version < OLD.version OR NEW.updated_at < OLD.updated_at THEN
        RAISE EXCEPTION 'Task version and update time cannot move backwards'
            USING ERRCODE = '23514';
    END IF;
    IF OLD.status <> 'CREATED' AND NEW.status = OLD.status AND
       (NEW.version IS DISTINCT FROM OLD.version OR
        NEW.updated_at IS DISTINCT FROM OLD.updated_at) THEN
        RAISE EXCEPTION 'Claimed task metadata requires a state transition'
            USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER production_task_metadata_guard
    BEFORE UPDATE ON production_task
    FOR EACH ROW EXECUTE FUNCTION guard_task_metadata_update();

-- These are intentionally separate database principals. A runtime login
-- must not inherit migration/schema privileges or be able to disable guards.
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM pg_roles
        WHERE rolname = 'rowad_runtime' AND
              (rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls)
    ) OR pg_has_role('rowad_runtime', 'rowad_migrator', 'MEMBER')
      OR pg_has_role('rowad_runtime', 'pg_write_all_data', 'MEMBER')
      OR has_schema_privilege('rowad_runtime', current_schema(), 'CREATE')
      OR has_database_privilege('rowad_runtime', current_database(), 'CREATE') THEN
        RAISE EXCEPTION 'rowad_runtime has migration or administrative privileges';
    END IF;
END;
$$;

-- Historical user, catalog, file, brand and document references are already
-- protected by RESTRICT FKs and immutable document/brand triggers in V2-V6.
-- Leave those checks and privileges intact; no edit-anything role is added.

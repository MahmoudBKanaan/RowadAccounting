-- New task drafts can bind options and files to the selected order line.
-- Nullable attachment ownership keeps older task-wide files readable.
ALTER TABLE task_attachment ADD COLUMN order_line_id UUID;
ALTER TABLE task_attachment ADD CONSTRAINT task_attachment_order_line_fk
    FOREIGN KEY (task_id, order_line_id)
    REFERENCES task_order_line(task_id, order_line_id) ON DELETE CASCADE;

CREATE TABLE task_line_application_option (
    task_id UUID NOT NULL,
    order_line_id UUID NOT NULL,
    option_code VARCHAR(32) NOT NULL REFERENCES application_option(code),
    label_snapshot VARCHAR(200) NOT NULL,
    PRIMARY KEY (task_id, order_line_id, option_code),
    FOREIGN KEY (task_id, order_line_id)
        REFERENCES task_order_line(task_id, order_line_id) ON DELETE CASCADE
);

CREATE FUNCTION guard_task_line_option_change() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE parent_status VARCHAR(11); current_label VARCHAR(200); option_active BOOLEAN;
BEGIN
    SELECT status INTO parent_status FROM production_task
    WHERE id = CASE WHEN TG_OP = 'DELETE' THEN OLD.task_id ELSE NEW.task_id END;
    IF FOUND AND parent_status <> 'CREATED' THEN
        RAISE EXCEPTION 'Started task options are immutable' USING ERRCODE='23514';
    END IF;
    IF TG_OP = 'UPDATE' THEN
        RAISE EXCEPTION 'Replace task options with delete and insert' USING ERRCODE='23514';
    END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    SELECT name_ar, active INTO current_label, option_active
    FROM application_option WHERE code=NEW.option_code;
    IF NOT FOUND OR NOT option_active OR NEW.label_snapshot IS DISTINCT FROM current_label THEN
        RAISE EXCEPTION 'Task option must copy an active current Arabic label'
            USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER task_line_option_guard
    BEFORE INSERT OR UPDATE OR DELETE ON task_line_application_option
    FOR EACH ROW EXECUTE FUNCTION guard_task_line_option_change();

GRANT SELECT, INSERT, UPDATE, DELETE ON task_line_application_option TO rowad_runtime;

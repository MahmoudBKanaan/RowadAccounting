-- A deleted draft task must not make its source order item eligible for a second task.
CREATE TABLE task_order_line_claim (
    order_line_id UUID PRIMARY KEY REFERENCES order_line(id) ON DELETE RESTRICT,
    first_task_id UUID NOT NULL
);
INSERT INTO task_order_line_claim(order_line_id, first_task_id)
SELECT order_line_id, task_id FROM task_order_line;
GRANT SELECT, INSERT ON task_order_line_claim TO rowad_runtime;

CREATE FUNCTION claim_task_order_line_once() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO task_order_line_claim(order_line_id, first_task_id)
    VALUES (NEW.order_line_id, NEW.task_id);
    RETURN NEW;
END;
$$;
CREATE TRIGGER task_order_line_claim_once BEFORE INSERT ON task_order_line
    FOR EACH ROW EXECUTE FUNCTION claim_task_order_line_once();

CREATE OR REPLACE FUNCTION guard_linked_order_line_change() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM task_order_line_claim WHERE order_line_id=OLD.id) THEN
        RAISE EXCEPTION 'Order line was claimed by a production task' USING ERRCODE='23514';
    END IF;
    RETURN CASE WHEN TG_OP='DELETE' THEN OLD ELSE NEW END;
END;
$$;

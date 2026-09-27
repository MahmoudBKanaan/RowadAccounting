-- Existing independent tasks remain readable. New task commands link saved order lines.
CREATE TABLE task_order_line (
    task_id UUID NOT NULL REFERENCES production_task(id) ON DELETE CASCADE,
    order_line_id UUID NOT NULL UNIQUE REFERENCES order_line(id) ON DELETE RESTRICT,
    position SMALLINT NOT NULL CHECK (position BETWEEN 1 AND 100),
    PRIMARY KEY (task_id, order_line_id),
    UNIQUE (task_id, position)
);

CREATE FUNCTION guard_task_order_line() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE selected_order UUID; task_creator UUID; order_creator UUID;
BEGIN
    SELECT l.order_id, o.created_by INTO selected_order, order_creator
    FROM order_line l JOIN sales_order o ON o.id=l.order_id
    WHERE l.id=NEW.order_line_id FOR SHARE OF o;
    SELECT created_by INTO task_creator FROM production_task WHERE id=NEW.task_id;
    IF selected_order IS NULL OR task_creator IS NULL OR task_creator <> order_creator THEN
        RAISE EXCEPTION 'Task line must belong to an order created by the task creator'
            USING ERRCODE='23514';
    END IF;
    IF EXISTS (SELECT 1 FROM task_order_line link JOIN order_line l ON l.id=link.order_line_id
               WHERE link.task_id=NEW.task_id AND l.order_id<>selected_order) THEN
        RAISE EXCEPTION 'Task lines must belong to one order' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER task_order_line_guard BEFORE INSERT OR UPDATE ON task_order_line
    FOR EACH ROW EXECUTE FUNCTION guard_task_order_line();

CREATE FUNCTION guard_linked_order_line_change() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM task_order_line WHERE order_line_id=OLD.id) THEN
        RAISE EXCEPTION 'Order line is linked to a production task' USING ERRCODE='23514';
    END IF;
    RETURN CASE WHEN TG_OP='DELETE' THEN OLD ELSE NEW END;
END;
$$;
CREATE TRIGGER linked_order_line_guard BEFORE UPDATE OR DELETE ON order_line
    FOR EACH ROW EXECUTE FUNCTION guard_linked_order_line_change();

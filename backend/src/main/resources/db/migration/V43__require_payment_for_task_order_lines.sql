-- Keep the order row locked through task creation, serializing with payment and refund.
-- Historical links stay intact when a previously paid order is later refunded.
CREATE OR REPLACE FUNCTION guard_task_order_line() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE selected_order UUID; task_creator UUID; order_creator UUID; payment_status TEXT;
BEGIN
    SELECT l.order_id, o.created_by, o.status
    INTO selected_order, order_creator, payment_status
    FROM order_line l JOIN sales_order o ON o.id=l.order_id
    WHERE l.id=NEW.order_line_id FOR SHARE OF o;
    SELECT created_by INTO task_creator FROM production_task WHERE id=NEW.task_id;
    IF selected_order IS NULL OR task_creator IS NULL OR task_creator <> order_creator THEN
        RAISE EXCEPTION 'Task line must belong to an order created by the task creator'
            USING ERRCODE='23514';
    END IF;
    IF payment_status NOT IN ('PARTIALLY_PAID', 'PAID') THEN
        RAISE EXCEPTION 'Task line requires a partially or fully paid order'
            USING ERRCODE='23514';
    END IF;
    IF EXISTS (SELECT 1 FROM task_order_line link JOIN order_line l ON l.id=link.order_line_id
               WHERE link.task_id=NEW.task_id AND l.order_id<>selected_order) THEN
        RAISE EXCEPTION 'Task lines must belong to one order' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END;
$$;

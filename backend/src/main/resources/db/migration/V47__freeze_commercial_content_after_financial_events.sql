-- Financial rows can be inserted before the order's status/link is updated.
-- Freeze commercial content at the event itself, including within that same
-- transaction. Preserve V42's installment/review transitions and all existing
-- issued-document, arithmetic and deferred reconciliation guards.
CREATE FUNCTION lock_order_for_financial_event() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    PERFORM id FROM sales_order WHERE id = NEW.order_id FOR UPDATE;
    RETURN NEW;
END;
$$;

CREATE TRIGGER order_payment_parent_lock BEFORE INSERT ON order_payment
    FOR EACH ROW EXECUTE FUNCTION lock_order_for_financial_event();
CREATE TRIGGER invoice_parent_lock BEFORE INSERT ON invoice
    FOR EACH ROW EXECUTE FUNCTION lock_order_for_financial_event();

CREATE FUNCTION guard_recorded_order_commercial_content() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
DECLARE
    target_id UUID;
    has_event BOOLEAN;
BEGIN
    IF TG_TABLE_NAME = 'sales_order' THEN
        target_id := OLD.id;
    ELSE
        IF TG_OP = 'INSERT' THEN target_id := NEW.order_id;
        ELSE target_id := OLD.order_id; END IF;
        -- Use the same parent lock as event insertion. A concurrent event and
        -- line edit must observe each other after acquiring this lock.
        PERFORM id FROM sales_order WHERE id = target_id FOR UPDATE;
        IF TG_OP = 'DELETE' AND NOT FOUND THEN RETURN OLD; END IF;
    END IF;
    SELECT EXISTS (SELECT 1 FROM order_payment WHERE order_id = target_id)
        OR EXISTS (SELECT 1 FROM invoice WHERE order_id = target_id) INTO has_event;
    IF has_event AND (TG_TABLE_NAME = 'order_line' OR TG_OP = 'DELETE') THEN
        RAISE EXCEPTION 'Recorded financial events freeze commercial order content'
            USING ERRCODE = '23514';
    END IF;
    IF has_event AND TG_TABLE_NAME = 'sales_order' THEN
        -- invoice_id is linked after invoice insertion; status/version and
        -- review metadata are independently constrained by existing guards.
        IF to_jsonb(NEW) - ARRAY['status','invoice_id','version','updated_at',
                'review_status','review_note','reviewed_by','reviewed_at','review_version']
            IS DISTINCT FROM to_jsonb(OLD) - ARRAY['status','invoice_id','version','updated_at',
                'review_status','review_note','reviewed_by','reviewed_at','review_version'] THEN
            RAISE EXCEPTION 'Recorded financial events freeze commercial order content'
                USING ERRCODE = '23514';
        END IF;
    END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER sales_order_recorded_commercial_guard BEFORE UPDATE OR DELETE ON sales_order
    FOR EACH ROW EXECUTE FUNCTION guard_recorded_order_commercial_content();
CREATE TRIGGER order_line_recorded_commercial_guard BEFORE INSERT OR UPDATE OR DELETE ON order_line
    FOR EACH ROW EXECUTE FUNCTION guard_recorded_order_commercial_content();

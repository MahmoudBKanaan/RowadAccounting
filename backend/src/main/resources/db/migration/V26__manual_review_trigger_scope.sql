-- Record fields on distinct trigger tables must be accessed in separate branches.
CREATE OR REPLACE FUNCTION assert_order_manual_review() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE target_id UUID; flagged BOOLEAN;
BEGIN
    IF TG_TABLE_NAME='sales_order' THEN
        target_id := NEW.id;
    ELSIF TG_OP='DELETE' THEN
        target_id := OLD.order_id;
    ELSE
        target_id := NEW.order_id;
    END IF;
    SELECT manual_review_required INTO flagged FROM sales_order WHERE id=target_id;
    IF FOUND AND NOT flagged AND EXISTS (
        SELECT 1 FROM order_line WHERE order_id=target_id AND manual_price_used
    ) THEN
        RAISE EXCEPTION 'Manual price requires manager review flag' USING ERRCODE='23514';
    END IF;
    RETURN NULL;
END;
$$;

-- Keep historical orders intact while allowing independently priced order lines.
ALTER TABLE sales_order ADD COLUMN manual_review_required BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE order_line ADD COLUMN item_count INTEGER NOT NULL DEFAULT 1 CHECK (item_count BETWEEN 1 AND 100000);
ALTER TABLE order_line ADD COLUMN length_m NUMERIC(10,3) CHECK (length_m > 0);
ALTER TABLE order_line ADD COLUMN width_m NUMERIC(10,3) CHECK (width_m > 0);
ALTER TABLE order_line ADD COLUMN fixed_addon_gross NUMERIC(16,2) NOT NULL DEFAULT 0 CHECK (fixed_addon_gross >= 0);
ALTER TABLE order_line ADD COLUMN line_discount_pct SMALLINT NOT NULL DEFAULT 0 CHECK (line_discount_pct IN (0,5,10,20));
ALTER TABLE order_line ADD COLUMN manual_price_used BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE order_line ADD COLUMN selected_option_ids TEXT NOT NULL DEFAULT '';
ALTER TABLE order_line ADD COLUMN selected_option_labels TEXT NOT NULL DEFAULT '';
UPDATE order_line l SET manual_price_used=TRUE FROM sales_order o
 WHERE l.order_id=o.id AND o.pricing_mode='MANUAL';
UPDATE sales_order SET manual_review_required=TRUE WHERE pricing_mode='MANUAL';

ALTER TABLE sales_order DROP CONSTRAINT sales_order_amounts;
ALTER TABLE sales_order ADD CONSTRAINT sales_order_amounts CHECK (
    total_before_discount > 0 AND discount_amount >= 0
    AND net_amount > 0 AND vat_amount >= 0
    AND gross_total > 0 AND gross_total <= 100000000.00
    AND discount_amount < total_before_discount
    AND gross_total = total_before_discount - discount_amount
    AND gross_total = net_amount + vat_amount
    AND (discount_pct = 0 OR discount_amount = round(total_before_discount * discount_pct / 100.0, 2))
);
ALTER TABLE order_line DROP CONSTRAINT order_line_amounts;
ALTER TABLE order_line ADD CONSTRAINT order_line_amounts CHECK (
    gross_before_discount > 0 AND discount_amount >= 0
    AND gross_after_discount > 0 AND net_amount > 0 AND vat_amount >= 0
    AND gross_before_discount = round(applied_unit_price_gross * quantity + fixed_addon_gross, 2)
    AND discount_amount < gross_before_discount
    AND gross_after_discount = gross_before_discount - discount_amount
    AND gross_after_discount = net_amount + vat_amount
    AND net_amount = round(gross_after_discount / (1 + vat_rate_pct / 100.0), 2)
);

-- A paid order's review flag is part of its frozen commercial record.
CREATE FUNCTION guard_order_manual_review_change() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF (OLD.status <> 'PENDING_PAYMENT' OR NEW.status <> 'PENDING_PAYMENT'
        OR OLD.invoice_id IS NOT NULL OR NEW.invoice_id IS NOT NULL)
       AND NEW.manual_review_required IS DISTINCT FROM OLD.manual_review_required THEN
        RAISE EXCEPTION 'Issued or paid order review flag is immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER sales_order_review_guard BEFORE UPDATE ON sales_order
    FOR EACH ROW EXECUTE FUNCTION guard_order_manual_review_change();

CREATE FUNCTION assert_order_manual_review() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE target_id UUID; flagged BOOLEAN;
BEGIN
    target_id := CASE WHEN TG_TABLE_NAME='sales_order' THEN NEW.id
        WHEN TG_OP='DELETE' THEN OLD.order_id ELSE NEW.order_id END;
    SELECT manual_review_required INTO flagged FROM sales_order WHERE id=target_id;
    IF FOUND AND NOT flagged AND EXISTS (
        SELECT 1 FROM order_line WHERE order_id=target_id AND manual_price_used
    ) THEN
        RAISE EXCEPTION 'Manual price requires manager review flag' USING ERRCODE='23514';
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER sales_order_review_match AFTER INSERT OR UPDATE ON sales_order
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION assert_order_manual_review();
CREATE CONSTRAINT TRIGGER order_line_review_match AFTER INSERT OR UPDATE OR DELETE ON order_line
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION assert_order_manual_review();

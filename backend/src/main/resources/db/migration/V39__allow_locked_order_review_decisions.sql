-- A manager may review a manual price after invoice, payment or refund.
-- Keep the original commercial and financial guards; only a review-only
-- metadata transition may advance a locked order's version.
CREATE OR REPLACE FUNCTION guard_sales_order_change() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.status <> 'PENDING_PAYMENT' THEN
            RAISE EXCEPTION 'Paid or refunded orders cannot be deleted' USING ERRCODE = '23514';
        END IF;
        RETURN OLD;
    END IF;
    IF (OLD.status <> 'PENDING_PAYMENT' OR NEW.status <> 'PENDING_PAYMENT') AND (
        NEW.number_value IS DISTINCT FROM OLD.number_value OR
        NEW.created_by IS DISTINCT FROM OLD.created_by OR
        NEW.customer_name IS DISTINCT FROM OLD.customer_name OR
        NEW.customer_phone IS DISTINCT FROM OLD.customer_phone OR
        NEW.buyer_vat_number IS DISTINCT FROM OLD.buyer_vat_number OR
        NEW.buyer_address IS DISTINCT FROM OLD.buyer_address OR
        NEW.pricing_mode IS DISTINCT FROM OLD.pricing_mode OR
        NEW.discount_pct IS DISTINCT FROM OLD.discount_pct OR
        NEW.total_before_discount IS DISTINCT FROM OLD.total_before_discount OR
        NEW.discount_amount IS DISTINCT FROM OLD.discount_amount OR
        NEW.net_amount IS DISTINCT FROM OLD.net_amount OR
        NEW.vat_amount IS DISTINCT FROM OLD.vat_amount OR
        NEW.gross_total IS DISTINCT FROM OLD.gross_total
    ) THEN
        RAISE EXCEPTION 'Financial transition cannot rewrite commercial order content'
            USING ERRCODE = '23514';
    END IF;
    IF NEW.number_value IS DISTINCT FROM OLD.number_value
       OR NEW.created_by IS DISTINCT FROM OLD.created_by THEN
        RAISE EXCEPTION 'Order identity cannot change' USING ERRCODE = '23514';
    END IF;
    IF NEW.status IS DISTINCT FROM OLD.status AND NOT (
        (OLD.status = 'PENDING_PAYMENT' AND NEW.status = 'PAID') OR
        (OLD.status = 'PAID' AND NEW.status = 'REFUNDED')
    ) THEN
        RAISE EXCEPTION 'Invalid order financial-state transition' USING ERRCODE = '23514';
    END IF;
    IF NEW.version < OLD.version OR NEW.updated_at < OLD.updated_at THEN
        RAISE EXCEPTION 'Order version and update time cannot move backwards'
            USING ERRCODE = '23514';
    END IF;
    IF (OLD.status <> 'PENDING_PAYMENT' OR OLD.invoice_id IS NOT NULL)
       AND NEW.status IS NOT DISTINCT FROM OLD.status
       AND NEW.invoice_id IS NOT DISTINCT FROM OLD.invoice_id
       AND (NEW.version IS DISTINCT FROM OLD.version
            OR NEW.updated_at IS DISTINCT FROM OLD.updated_at)
       AND NOT (
           OLD.manual_review_required
           AND NEW.review_status IN ('INVESTIGATING', 'ACCEPTED')
           AND NEW.reviewed_by IS NOT NULL AND NEW.reviewed_at IS NOT NULL
           AND NEW.review_version = OLD.review_version + 1
           AND NEW.version = OLD.version + 1
           AND to_jsonb(NEW) - ARRAY['review_status','review_note','reviewed_by',
               'reviewed_at','review_version','version','updated_at']
               = to_jsonb(OLD) - ARRAY['review_status','review_note','reviewed_by',
               'reviewed_at','review_version','version','updated_at']
       ) THEN
        RAISE EXCEPTION 'Locked order metadata requires a financial, issue or review transition'
            USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

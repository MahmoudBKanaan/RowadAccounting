-- 03.07. V007 would collide with the already applied V7. Tighten the V3/V4
-- guards without rewriting their applied migration checksums or prior data.

-- The current KB MVP has exactly one inclusive VAT rate. A later rate change
-- needs a deliberate, versioned migration; old line snapshots remain intact.
ALTER TABLE order_line ADD CONSTRAINT order_line_mvp_vat_rate
    CHECK (vat_rate_pct = 15);

-- Existing V3 check constraints already reject invalid modes/discounts,
-- nonpositive or out-of-range prices/quantities/totals, malformed phones,
-- zero-rounded lines and inconsistent line arithmetic. Its deferred trigger
-- checks 1..100 lines and cross-row totals at transaction end.

-- A pending but invoiced order is commercially frozen too. The old line guard
-- checked only payment status, allowing direct SQL to edit issued unpaid lines.
CREATE OR REPLACE FUNCTION guard_order_line_change() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
DECLARE
    financial_status VARCHAR(20);
    issued_invoice_id UUID;
BEGIN
    IF TG_OP = 'UPDATE' AND NEW.order_id <> OLD.order_id THEN
        RAISE EXCEPTION 'Order line ownership cannot change' USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'INSERT' THEN
        SELECT status, invoice_id INTO financial_status, issued_invoice_id
          FROM sales_order WHERE id = NEW.order_id;
    ELSE
        SELECT status, invoice_id INTO financial_status, issued_invoice_id
          FROM sales_order WHERE id = OLD.order_id;
    END IF;
    IF TG_OP = 'DELETE' AND NOT FOUND THEN
        RETURN OLD; -- cascade from a permitted pending, unissued order delete
    END IF;
    IF financial_status IS DISTINCT FROM 'PENDING_PAYMENT'
       OR issued_invoice_id IS NOT NULL THEN
        RAISE EXCEPTION 'Issued or non-pending order lines are immutable'
            USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'DELETE' THEN
        RETURN OLD;
    END IF;
    RETURN NEW;
END;
$$;

-- No commercial rewrite may ride along with a pending -> paid transition.
-- The V4 issued-order guard and deferred financial-state triggers stay active.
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
            OR NEW.updated_at IS DISTINCT FROM OLD.updated_at) THEN
        RAISE EXCEPTION 'Locked order metadata requires a financial or issue transition'
            USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

-- V4 already keeps document snapshots immutable except for bounded renderer
-- cache metadata and makes payment/refund rows insert-only. Its deferrable
-- constraints validate pending/paid/refunded state against the unique full
-- payment, receipt and refund events at commit. Preserve those protections.

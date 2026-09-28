-- Keep every installment as an immutable event against the original order.
ALTER TABLE sales_order DROP CONSTRAINT sales_order_status_check;
ALTER TABLE sales_order ADD CONSTRAINT sales_order_status_check
    CHECK (status IN ('PENDING_PAYMENT', 'PARTIALLY_PAID', 'PAID', 'REFUNDED'));
ALTER TABLE order_payment DROP CONSTRAINT order_payment_order_id_key;
ALTER TABLE receipt DROP CONSTRAINT receipt_order_id_key;
CREATE INDEX order_payment_order_paid_idx ON order_payment(order_id, paid_at, id);
CREATE INDEX receipt_order_issued_idx ON receipt(order_id, issued_at, id);

-- Cent allocation can give a very small installment zero net or zero VAT.
ALTER TABLE order_payment DROP CONSTRAINT order_payment_net_amount_check;
ALTER TABLE order_payment ADD CONSTRAINT order_payment_net_amount_check CHECK (net_amount >= 0);

CREATE OR REPLACE FUNCTION guard_sales_order_change() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.status <> 'PENDING_PAYMENT' THEN
            RAISE EXCEPTION 'Orders with payments cannot be deleted' USING ERRCODE = '23514';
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
        (OLD.status = 'PENDING_PAYMENT' AND NEW.status IN ('PARTIALLY_PAID', 'PAID')) OR
        (OLD.status = 'PARTIALLY_PAID' AND NEW.status = 'PAID') OR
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
           OLD.status = 'PARTIALLY_PAID'
           AND NEW.version = OLD.version + 1
           AND NEW.updated_at >= OLD.updated_at
           AND to_jsonb(NEW) - ARRAY['version','updated_at']
               = to_jsonb(OLD) - ARRAY['version','updated_at']
           AND EXISTS (SELECT 1 FROM order_payment p WHERE p.order_id = OLD.id
               AND p.paid_at > OLD.updated_at)
       )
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

CREATE OR REPLACE FUNCTION assert_order_finance_consistency() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
DECLARE
    target_order_id UUID;
    order_row sales_order%ROWTYPE;
    invoice_row invoice%ROWTYPE;
    refund_row order_refund%ROWTYPE;
    paid_count BIGINT;
    received_net NUMERIC(16,2);
    received_vat NUMERIC(16,2);
    received_gross NUMERIC(16,2);
    latest_payment_at TIMESTAMPTZ;
    unreceipted_count BIGINT;
BEGIN
    IF TG_TABLE_NAME = 'sales_order' THEN
        target_order_id := NEW.id;
    ELSE
        target_order_id := NEW.order_id;
    END IF;
    SELECT * INTO order_row FROM sales_order WHERE id = target_order_id;
    IF NOT FOUND THEN RETURN NULL; END IF;
    SELECT * INTO invoice_row FROM invoice WHERE order_id = target_order_id;
    SELECT * INTO refund_row FROM order_refund WHERE order_id = target_order_id;
    SELECT count(*), coalesce(sum(net_amount), 0), coalesce(sum(vat_amount), 0),
           coalesce(sum(gross_amount), 0), max(paid_at)
      INTO paid_count, received_net, received_vat, received_gross, latest_payment_at
      FROM order_payment WHERE order_id = target_order_id;
    SELECT count(*) INTO unreceipted_count FROM order_payment p
      LEFT JOIN receipt r ON r.payment_id = p.id
      WHERE p.order_id = target_order_id
        AND (r.id IS NULL OR r.issued_at < p.paid_at);

    IF invoice_row.id IS DISTINCT FROM order_row.invoice_id THEN
        RAISE EXCEPTION 'Invoice and order links do not agree' USING ERRCODE = '23514';
    END IF;
    IF order_row.status = 'PENDING_PAYMENT' THEN
        IF paid_count <> 0 OR refund_row.id IS NOT NULL THEN
            RAISE EXCEPTION 'Pending order has financial events' USING ERRCODE = '23514';
        END IF;
    ELSIF order_row.status = 'PARTIALLY_PAID' THEN
        IF paid_count = 0 OR received_gross <= 0 OR
           received_gross >= order_row.gross_total OR refund_row.id IS NOT NULL THEN
            RAISE EXCEPTION 'Partial order balance is inconsistent' USING ERRCODE = '23514';
        END IF;
    ELSIF order_row.status IN ('PAID', 'REFUNDED') THEN
        IF paid_count = 0 OR received_net <> order_row.net_amount OR
           received_vat <> order_row.vat_amount OR
           received_gross <> order_row.gross_total OR
           (order_row.status = 'PAID' AND refund_row.id IS NOT NULL) OR
           (order_row.status = 'REFUNDED' AND refund_row.id IS NULL) THEN
            RAISE EXCEPTION 'Paid order and payment events do not reconcile' USING ERRCODE = '23514';
        END IF;
    END IF;
    IF received_net > order_row.net_amount OR received_vat > order_row.vat_amount
       OR received_gross > order_row.gross_total OR unreceipted_count <> 0 THEN
        RAISE EXCEPTION 'Payment allocations or receipts do not reconcile' USING ERRCODE = '23514';
    END IF;
    IF refund_row.id IS NOT NULL AND (
        refund_row.net_amount <> received_net OR
        refund_row.vat_amount <> received_vat OR
        refund_row.gross_amount <> received_gross OR
        refund_row.refunded_at < latest_payment_at OR
        NOT EXISTS (SELECT 1 FROM order_payment p WHERE p.id = refund_row.payment_id
            AND p.order_id = target_order_id)
    ) THEN
        RAISE EXCEPTION 'Refund is not the full collected amount' USING ERRCODE = '23514';
    END IF;
    IF invoice_row.id IS NOT NULL AND order_row.status = 'REFUNDED'
       AND invoice_row.issued_at > refund_row.refunded_at THEN
        RAISE EXCEPTION 'Invoice cannot be issued after a refund' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;

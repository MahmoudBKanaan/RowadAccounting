-- V003 would collide with existing V3. Document/payment/refund/receipt schema
-- follows the previously applied catalog/order migration without editing it.
CREATE SEQUENCE invoice_number_seq
    AS BIGINT INCREMENT BY 1 MINVALUE 1 MAXVALUE 99999999
    START WITH 1 NO CYCLE CACHE 1;
CREATE SEQUENCE receipt_number_seq
    AS BIGINT INCREMENT BY 1 MINVALUE 1 MAXVALUE 99999999
    START WITH 1 NO CYCLE CACHE 1;

CREATE TABLE invoice (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL UNIQUE REFERENCES sales_order(id) ON DELETE RESTRICT,
    number_value BIGINT NOT NULL UNIQUE CHECK (number_value BETWEEN 1 AND 99999999),
    number VARCHAR(10) GENERATED ALWAYS AS ('I-' || lpad(number_value::text, 8, '0')) STORED UNIQUE,
    issued_by UUID NOT NULL REFERENCES app_user(id) ON DELETE RESTRICT,
    issued_at TIMESTAMPTZ NOT NULL,
    snapshot_json JSONB NOT NULL CHECK (jsonb_typeof(snapshot_json) = 'object'),
    snapshot_html TEXT NOT NULL CHECK (btrim(snapshot_html) <> ''),
    template_version VARCHAR(64) NOT NULL CHECK (btrim(template_version) <> ''),
    logo_asset_id UUID,
    logo_version INTEGER,
    pdf_bytes BYTEA,
    pdf_sha256 VARCHAR(64),
    render_state VARCHAR(10) NOT NULL DEFAULT 'PENDING'
        CHECK (render_state IN ('PENDING', 'READY', 'FAILED')),
    render_error_code VARCHAR(100),
    render_attempts INTEGER NOT NULL DEFAULT 0 CHECK (render_attempts >= 0),
    rendered_at TIMESTAMPTZ,
    CONSTRAINT invoice_identity_order UNIQUE (id, order_id),
    CONSTRAINT invoice_logo_pair CHECK ((logo_asset_id IS NULL) = (logo_version IS NULL)),
    CONSTRAINT invoice_logo_fk FOREIGN KEY (logo_asset_id, logo_version)
        REFERENCES brand_asset(id, asset_version) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT invoice_pdf_valid CHECK (
        (render_state = 'READY' AND pdf_bytes IS NOT NULL AND pdf_sha256 IS NOT NULL
         AND rendered_at IS NOT NULL
         AND pdf_sha256 ~ '^[0-9a-f]{64}$'
         AND pdf_sha256 = encode(sha256(pdf_bytes), 'hex')
         AND octet_length(pdf_bytes) BETWEEN 1 AND 10000000)
        OR (render_state IN ('PENDING', 'FAILED') AND pdf_bytes IS NULL
            AND pdf_sha256 IS NULL AND rendered_at IS NULL)
    )
);
CREATE INDEX invoice_issued_at_idx ON invoice(issued_at);

-- The reciprocal pointer is metadata, not a fourth financial state.
ALTER TABLE sales_order ADD COLUMN invoice_id UUID UNIQUE;
ALTER TABLE sales_order ADD CONSTRAINT sales_order_invoice_pair_fk
    FOREIGN KEY (invoice_id, id) REFERENCES invoice(id, order_id)
    ON UPDATE RESTRICT ON DELETE RESTRICT;

CREATE TABLE order_payment (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL UNIQUE REFERENCES sales_order(id) ON DELETE RESTRICT,
    confirmed_by UUID NOT NULL REFERENCES app_user(id) ON DELETE RESTRICT,
    paid_at TIMESTAMPTZ NOT NULL,
    net_amount NUMERIC(16,2) NOT NULL CHECK (net_amount > 0),
    vat_amount NUMERIC(16,2) NOT NULL CHECK (vat_amount >= 0),
    gross_amount NUMERIC(16,2) NOT NULL CHECK (gross_amount > 0),
    CONSTRAINT order_payment_amounts CHECK (gross_amount = net_amount + vat_amount),
    CONSTRAINT order_payment_identity_order UNIQUE (id, order_id),
    CONSTRAINT order_payment_identity_actor UNIQUE (id, confirmed_by)
);
CREATE INDEX order_payment_paid_at_actor_idx ON order_payment(paid_at, confirmed_by);

CREATE TABLE order_refund (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL UNIQUE REFERENCES sales_order(id) ON DELETE RESTRICT,
    payment_id UUID NOT NULL UNIQUE,
    confirmed_by UUID NOT NULL REFERENCES app_user(id) ON DELETE RESTRICT,
    refunded_at TIMESTAMPTZ NOT NULL,
    net_amount NUMERIC(16,2) NOT NULL CHECK (net_amount > 0),
    vat_amount NUMERIC(16,2) NOT NULL CHECK (vat_amount >= 0),
    gross_amount NUMERIC(16,2) NOT NULL CHECK (gross_amount > 0),
    note VARCHAR(1000) CHECK (note IS NULL OR btrim(note) <> ''),
    CONSTRAINT order_refund_amounts CHECK (gross_amount = net_amount + vat_amount),
    CONSTRAINT order_refund_payment_order_fk FOREIGN KEY (payment_id, order_id)
        REFERENCES order_payment(id, order_id) ON UPDATE RESTRICT ON DELETE RESTRICT
);
CREATE INDEX order_refund_refunded_at_actor_idx ON order_refund(refunded_at, confirmed_by);

CREATE TABLE receipt (
    id UUID PRIMARY KEY,
    payment_id UUID NOT NULL UNIQUE,
    order_id UUID NOT NULL UNIQUE,
    invoice_id UUID,
    number_value BIGINT NOT NULL UNIQUE CHECK (number_value BETWEEN 1 AND 99999999),
    number VARCHAR(10) GENERATED ALWAYS AS ('R-' || lpad(number_value::text, 8, '0')) STORED UNIQUE,
    issued_by UUID NOT NULL REFERENCES app_user(id) ON DELETE RESTRICT,
    issued_at TIMESTAMPTZ NOT NULL,
    snapshot_json JSONB NOT NULL CHECK (jsonb_typeof(snapshot_json) = 'object'),
    snapshot_html TEXT NOT NULL CHECK (btrim(snapshot_html) <> ''),
    template_version VARCHAR(64) NOT NULL CHECK (btrim(template_version) <> ''),
    logo_asset_id UUID,
    logo_version INTEGER,
    pdf_bytes BYTEA,
    pdf_sha256 VARCHAR(64),
    render_state VARCHAR(10) NOT NULL DEFAULT 'PENDING'
        CHECK (render_state IN ('PENDING', 'READY', 'FAILED')),
    render_error_code VARCHAR(100),
    render_attempts INTEGER NOT NULL DEFAULT 0 CHECK (render_attempts >= 0),
    rendered_at TIMESTAMPTZ,
    CONSTRAINT receipt_payment_order_fk FOREIGN KEY (payment_id, order_id)
        REFERENCES order_payment(id, order_id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT receipt_payment_actor_fk FOREIGN KEY (payment_id, issued_by)
        REFERENCES order_payment(id, confirmed_by) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT receipt_invoice_order_fk FOREIGN KEY (invoice_id, order_id)
        REFERENCES invoice(id, order_id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT receipt_logo_pair CHECK ((logo_asset_id IS NULL) = (logo_version IS NULL)),
    CONSTRAINT receipt_logo_fk FOREIGN KEY (logo_asset_id, logo_version)
        REFERENCES brand_asset(id, asset_version) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT receipt_pdf_valid CHECK (
        (render_state = 'READY' AND pdf_bytes IS NOT NULL AND pdf_sha256 IS NOT NULL
         AND rendered_at IS NOT NULL
         AND pdf_sha256 ~ '^[0-9a-f]{64}$'
         AND pdf_sha256 = encode(sha256(pdf_bytes), 'hex')
         AND octet_length(pdf_bytes) BETWEEN 1 AND 10000000)
        OR (render_state IN ('PENDING', 'FAILED') AND pdf_bytes IS NULL
            AND pdf_sha256 IS NULL AND rendered_at IS NULL)
    )
);
CREATE INDEX receipt_issued_at_idx ON receipt(issued_at);

CREATE FUNCTION guard_document_creation() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
DECLARE
    current_status VARCHAR(20);
    linked_invoice_id UUID;
BEGIN
    IF TG_TABLE_NAME = 'invoice' THEN
        SELECT status INTO current_status FROM sales_order WHERE id = NEW.order_id;
        IF current_status = 'REFUNDED' THEN
            RAISE EXCEPTION 'Invoice cannot be issued after a refund' USING ERRCODE = '23514';
        END IF;
    ELSE
        SELECT invoice_id INTO linked_invoice_id FROM sales_order WHERE id = NEW.order_id;
        IF NEW.invoice_id IS DISTINCT FROM linked_invoice_id THEN
            RAISE EXCEPTION 'Receipt invoice reference must match the link at creation'
                USING ERRCODE = '23514';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER invoice_creation_guard
    BEFORE INSERT ON invoice FOR EACH ROW EXECUTE FUNCTION guard_document_creation();
CREATE TRIGGER receipt_creation_guard
    BEFORE INSERT ON receipt FOR EACH ROW EXECUTE FUNCTION guard_document_creation();

-- Document identity, actor, exact HTML/template, logo and JSON snapshots can
-- never be revised. Only the bounded renderer cache is mutable until READY.
CREATE FUNCTION guard_document_cache_update() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'Issued documents cannot be deleted' USING ERRCODE = '23514';
    END IF;
    IF NEW.id IS DISTINCT FROM OLD.id OR
       NEW.order_id IS DISTINCT FROM OLD.order_id OR
       NEW.number_value IS DISTINCT FROM OLD.number_value OR
       NEW.issued_by IS DISTINCT FROM OLD.issued_by OR
       NEW.issued_at IS DISTINCT FROM OLD.issued_at OR
       NEW.snapshot_json IS DISTINCT FROM OLD.snapshot_json OR
       NEW.snapshot_html IS DISTINCT FROM OLD.snapshot_html OR
       NEW.template_version IS DISTINCT FROM OLD.template_version OR
       NEW.logo_asset_id IS DISTINCT FROM OLD.logo_asset_id OR
       NEW.logo_version IS DISTINCT FROM OLD.logo_version THEN
        RAISE EXCEPTION 'Issued document snapshot and identity are immutable' USING ERRCODE = '23514';
    END IF;
    IF TG_TABLE_NAME = 'receipt' THEN
        IF NEW.payment_id IS DISTINCT FROM OLD.payment_id OR
           NEW.invoice_id IS DISTINCT FROM OLD.invoice_id THEN
            RAISE EXCEPTION 'Issued receipt payment and invoice links are immutable' USING ERRCODE = '23514';
        END IF;
    END IF;
    IF OLD.render_state = 'READY' OR NEW.render_attempts < OLD.render_attempts THEN
        RAISE EXCEPTION 'Rendered document cache cannot be replaced' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER invoice_immutable_snapshot
    BEFORE UPDATE OR DELETE ON invoice
    FOR EACH ROW EXECUTE FUNCTION guard_document_cache_update();
CREATE TRIGGER receipt_immutable_snapshot
    BEFORE UPDATE OR DELETE ON receipt
    FOR EACH ROW EXECUTE FUNCTION guard_document_cache_update();

CREATE FUNCTION reject_financial_event_change() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Payment and refund events are immutable' USING ERRCODE = '23514';
END;
$$;
CREATE TRIGGER order_payment_immutable
    BEFORE UPDATE OR DELETE ON order_payment
    FOR EACH ROW EXECUTE FUNCTION reject_financial_event_change();
CREATE TRIGGER order_refund_immutable
    BEFORE UPDATE OR DELETE ON order_refund
    FOR EACH ROW EXECUTE FUNCTION reject_financial_event_change();

-- The earlier V3 guard covers paid/refunded orders. Issued pending orders must
-- also freeze commercial fields and cannot lose their invoice relation.
CREATE FUNCTION guard_issued_order_change() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.invoice_id IS NOT NULL THEN
            RAISE EXCEPTION 'Issued orders cannot be deleted' USING ERRCODE = '23514';
        END IF;
        RETURN OLD;
    END IF;
    IF OLD.invoice_id IS NOT NULL AND NEW.invoice_id IS DISTINCT FROM OLD.invoice_id THEN
        RAISE EXCEPTION 'Issued invoice link cannot change' USING ERRCODE = '23514';
    END IF;
    IF OLD.invoice_id IS NOT NULL OR NEW.invoice_id IS NOT NULL THEN
        IF NEW.customer_name IS DISTINCT FROM OLD.customer_name OR
           NEW.customer_phone IS DISTINCT FROM OLD.customer_phone OR
           NEW.buyer_vat_number IS DISTINCT FROM OLD.buyer_vat_number OR
           NEW.buyer_address IS DISTINCT FROM OLD.buyer_address OR
           NEW.pricing_mode IS DISTINCT FROM OLD.pricing_mode OR
           NEW.discount_pct IS DISTINCT FROM OLD.discount_pct OR
           NEW.total_before_discount IS DISTINCT FROM OLD.total_before_discount OR
           NEW.discount_amount IS DISTINCT FROM OLD.discount_amount OR
           NEW.net_amount IS DISTINCT FROM OLD.net_amount OR
           NEW.vat_amount IS DISTINCT FROM OLD.vat_amount OR
           NEW.gross_total IS DISTINCT FROM OLD.gross_total THEN
            RAISE EXCEPTION 'Issued order content is immutable' USING ERRCODE = '23514';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER sales_order_issued_guard
    BEFORE UPDATE OR DELETE ON sales_order
    FOR EACH ROW EXECUTE FUNCTION guard_issued_order_change();

-- Enforce the cross-table state machine after all rows in a business command
-- have been written. Services must lock/recheck the order and write atomically.
CREATE FUNCTION assert_order_finance_consistency() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
DECLARE
    target_order_id UUID;
    order_row sales_order%ROWTYPE;
    invoice_row invoice%ROWTYPE;
    payment_row order_payment%ROWTYPE;
    refund_row order_refund%ROWTYPE;
    receipt_row receipt%ROWTYPE;
BEGIN
    IF TG_TABLE_NAME = 'sales_order' THEN
        target_order_id := NEW.id;
    ELSIF TG_TABLE_NAME = 'invoice' OR TG_TABLE_NAME = 'order_payment'
       OR TG_TABLE_NAME = 'order_refund' OR TG_TABLE_NAME = 'receipt' THEN
        target_order_id := NEW.order_id;
    END IF;
    SELECT * INTO order_row FROM sales_order WHERE id = target_order_id;
    IF NOT FOUND THEN
        RETURN NULL;
    END IF;
    SELECT * INTO invoice_row FROM invoice WHERE order_id = target_order_id;
    SELECT * INTO payment_row FROM order_payment WHERE order_id = target_order_id;
    SELECT * INTO refund_row FROM order_refund WHERE order_id = target_order_id;
    SELECT * INTO receipt_row FROM receipt WHERE order_id = target_order_id;

    IF invoice_row.id IS DISTINCT FROM order_row.invoice_id THEN
        RAISE EXCEPTION 'Invoice and order links do not agree' USING ERRCODE = '23514';
    END IF;
    IF invoice_row.id IS NOT NULL AND order_row.status = 'REFUNDED'
       AND invoice_row.issued_at > refund_row.refunded_at THEN
        RAISE EXCEPTION 'Invoice cannot be issued after a refund' USING ERRCODE = '23514';
    END IF;
    IF order_row.status = 'PENDING_PAYMENT' THEN
        IF payment_row.id IS NOT NULL OR refund_row.id IS NOT NULL OR receipt_row.id IS NOT NULL THEN
            RAISE EXCEPTION 'Pending order has financial events' USING ERRCODE = '23514';
        END IF;
    ELSIF order_row.status = 'PAID' THEN
        IF payment_row.id IS NULL OR refund_row.id IS NOT NULL THEN
            RAISE EXCEPTION 'Paid order requires one payment and no refund' USING ERRCODE = '23514';
        END IF;
    ELSIF order_row.status = 'REFUNDED' THEN
        IF payment_row.id IS NULL OR refund_row.id IS NULL THEN
            RAISE EXCEPTION 'Refunded order requires payment and refund' USING ERRCODE = '23514';
        END IF;
    END IF;
    IF payment_row.id IS NOT NULL THEN
        IF payment_row.net_amount <> order_row.net_amount OR
           payment_row.vat_amount <> order_row.vat_amount OR
           payment_row.gross_amount <> order_row.gross_total OR
           receipt_row.payment_id IS DISTINCT FROM payment_row.id OR
           receipt_row.issued_at < payment_row.paid_at THEN
            RAISE EXCEPTION 'Payment, order and receipt snapshots do not agree'
                USING ERRCODE = '23514';
        END IF;
    END IF;
    IF refund_row.id IS NOT NULL THEN
        IF refund_row.payment_id <> payment_row.id OR
           refund_row.net_amount <> payment_row.net_amount OR
           refund_row.vat_amount <> payment_row.vat_amount OR
           refund_row.gross_amount <> payment_row.gross_amount OR
           refund_row.refunded_at < payment_row.paid_at THEN
            RAISE EXCEPTION 'Refund is not the full original payment'
                USING ERRCODE = '23514';
        END IF;
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER sales_order_finance_consistent
    AFTER INSERT OR UPDATE ON sales_order DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION assert_order_finance_consistency();
CREATE CONSTRAINT TRIGGER invoice_finance_consistent
    AFTER INSERT ON invoice DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION assert_order_finance_consistency();
CREATE CONSTRAINT TRIGGER payment_finance_consistent
    AFTER INSERT ON order_payment DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION assert_order_finance_consistency();
CREATE CONSTRAINT TRIGGER refund_finance_consistent
    AFTER INSERT ON order_refund DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION assert_order_finance_consistency();
CREATE CONSTRAINT TRIGGER receipt_finance_consistent
    AFTER INSERT ON receipt DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION assert_order_finance_consistency();

GRANT SELECT, INSERT ON invoice, order_payment, order_refund, receipt TO rowad_runtime;
GRANT UPDATE (pdf_bytes, pdf_sha256, render_state, render_error_code,
              render_attempts, rendered_at) ON invoice, receipt TO rowad_runtime;
GRANT USAGE ON SEQUENCE invoice_number_seq, receipt_number_seq TO rowad_runtime;

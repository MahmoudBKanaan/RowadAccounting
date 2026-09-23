-- V1/V2 already exist; V002 would collide with the applied numeric version 2.
-- Category labels/codes are the implementation defaults in decision I004.
CREATE TABLE catalog_category (
    id UUID PRIMARY KEY,
    code VARCHAR(64) NOT NULL UNIQUE,
    name_ar VARCHAR(100) NOT NULL CHECK (btrim(name_ar) <> ''),
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    CONSTRAINT catalog_category_code_format CHECK (code ~ '^[A-Z][A-Z0-9_]*$')
);

INSERT INTO catalog_category (id, code, name_ar) VALUES
    ('00000000-0000-4000-8000-000000000001', 'PRINTING', 'الطباعة'),
    ('00000000-0000-4000-8000-000000000002', 'SIGNAGE', 'اللوحات والواجهات'),
    ('00000000-0000-4000-8000-000000000003', 'PROMOTIONAL', 'المنتجات الدعائية'),
    ('00000000-0000-4000-8000-000000000004', 'DESIGN', 'التصميم والهوية'),
    ('00000000-0000-4000-8000-000000000005', 'FABRICATION', 'التصنيع والقص'),
    ('00000000-0000-4000-8000-000000000006', 'INSTALLATION', 'التركيب'),
    ('00000000-0000-4000-8000-000000000007', 'OTHER', 'أخرى');

-- Stable category identity cannot be silently reassigned to another code.
CREATE FUNCTION reject_category_code_change() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.code IS DISTINCT FROM OLD.code THEN
        RAISE EXCEPTION 'Catalog category code is immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER catalog_category_code_immutable
    BEFORE UPDATE ON catalog_category
    FOR EACH ROW EXECUTE FUNCTION reject_category_code_change();

CREATE TABLE catalog_item (
    id UUID PRIMARY KEY,
    name_ar VARCHAR(200) NOT NULL CHECK (btrim(name_ar) <> ''),
    category_id UUID NOT NULL REFERENCES catalog_category(id) ON DELETE RESTRICT,
    kind VARCHAR(7) NOT NULL CHECK (kind IN ('PRODUCT', 'SERVICE')),
    unit VARCHAR(50) NOT NULL CHECK (btrim(unit) <> ''),
    gross_price NUMERIC(16,2),
    active BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    CONSTRAINT catalog_item_price_valid CHECK (
        gross_price IS NULL OR (gross_price > 0 AND gross_price <= 1000000.00)
    ),
    CONSTRAINT catalog_item_active_has_price CHECK (NOT active OR gross_price IS NOT NULL)
);
CREATE INDEX catalog_item_category_idx ON catalog_item(category_id);
CREATE INDEX catalog_item_active_kind_idx ON catalog_item(active, kind);

-- Exact source-mandated eight-digit order sequence: first 00000000.
CREATE SEQUENCE order_number_seq
    AS BIGINT INCREMENT BY 1 MINVALUE 0 MAXVALUE 99999999
    START WITH 0 NO CYCLE CACHE 1;

CREATE TABLE sales_order (
    id UUID PRIMARY KEY,
    number_value BIGINT NOT NULL UNIQUE CHECK (number_value BETWEEN 0 AND 99999999),
    created_by UUID NOT NULL REFERENCES app_user(id) ON DELETE RESTRICT,
    customer_name VARCHAR(200) CHECK (customer_name IS NULL OR btrim(customer_name) <> ''),
    customer_phone VARCHAR(10) CHECK (customer_phone IS NULL OR customer_phone ~ '^05[0-9]{8}$'),
    buyer_vat_number VARCHAR(30) CHECK (buyer_vat_number IS NULL OR btrim(buyer_vat_number) <> ''),
    buyer_address VARCHAR(500) CHECK (buyer_address IS NULL OR btrim(buyer_address) <> ''),
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING_PAYMENT'
        CHECK (status IN ('PENDING_PAYMENT', 'PAID', 'REFUNDED')),
    pricing_mode VARCHAR(7) NOT NULL CHECK (pricing_mode IN ('CATALOG', 'MANUAL')),
    discount_pct SMALLINT NOT NULL DEFAULT 0 CHECK (discount_pct IN (0, 5, 10, 20)),
    total_before_discount NUMERIC(16,2) NOT NULL,
    discount_amount NUMERIC(16,2) NOT NULL,
    net_amount NUMERIC(16,2) NOT NULL,
    vat_amount NUMERIC(16,2) NOT NULL,
    gross_total NUMERIC(16,2) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    CONSTRAINT sales_order_manual_discount CHECK (pricing_mode <> 'MANUAL' OR discount_pct = 0),
    CONSTRAINT sales_order_amounts CHECK (
        total_before_discount > 0 AND discount_amount >= 0
        AND net_amount > 0 AND vat_amount >= 0
        AND gross_total > 0 AND gross_total <= 100000000.00
        AND discount_amount < total_before_discount
        AND gross_total = total_before_discount - discount_amount
        AND gross_total = net_amount + vat_amount
        AND discount_amount = round(total_before_discount * discount_pct / 100.0, 2)
    )
);
CREATE INDEX sales_order_created_at_idx ON sales_order(created_at, id);
CREATE INDEX sales_order_creator_created_idx ON sales_order(created_by, created_at);
CREATE INDEX sales_order_status_created_idx ON sales_order(status, created_at);
CREATE INDEX sales_order_mobile_idx ON sales_order(customer_phone);

CREATE TABLE order_line (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES sales_order(id) ON DELETE CASCADE,
    position SMALLINT NOT NULL CHECK (position BETWEEN 1 AND 100),
    catalog_item_id UUID NOT NULL REFERENCES catalog_item(id) ON DELETE RESTRICT,
    category_id UUID NOT NULL REFERENCES catalog_category(id) ON DELETE RESTRICT,
    category_code_snapshot VARCHAR(64) NOT NULL CHECK (btrim(category_code_snapshot) <> ''),
    category_name_snapshot VARCHAR(100) NOT NULL CHECK (btrim(category_name_snapshot) <> ''),
    kind_snapshot VARCHAR(7) NOT NULL CHECK (kind_snapshot IN ('PRODUCT', 'SERVICE')),
    name_snapshot VARCHAR(200) NOT NULL CHECK (btrim(name_snapshot) <> ''),
    unit_snapshot VARCHAR(50) NOT NULL CHECK (btrim(unit_snapshot) <> ''),
    catalog_price_gross_snapshot NUMERIC(16,2) NOT NULL
        CHECK (catalog_price_gross_snapshot > 0 AND catalog_price_gross_snapshot <= 1000000.00),
    applied_unit_price_gross NUMERIC(16,2) NOT NULL
        CHECK (applied_unit_price_gross > 0 AND applied_unit_price_gross <= 1000000.00),
    quantity NUMERIC(12,3) NOT NULL CHECK (quantity > 0 AND quantity <= 100000.000),
    note VARCHAR(500) CHECK (note IS NULL OR btrim(note) <> ''),
    vat_rate_pct SMALLINT NOT NULL CHECK (vat_rate_pct BETWEEN 0 AND 100),
    gross_before_discount NUMERIC(16,2) NOT NULL,
    discount_amount NUMERIC(16,2) NOT NULL,
    net_amount NUMERIC(16,2) NOT NULL,
    vat_amount NUMERIC(16,2) NOT NULL,
    gross_after_discount NUMERIC(16,2) NOT NULL,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    CONSTRAINT order_line_position_once UNIQUE (order_id, position),
    CONSTRAINT order_line_amounts CHECK (
        gross_before_discount > 0 AND discount_amount >= 0
        AND gross_after_discount > 0 AND net_amount > 0 AND vat_amount >= 0
        AND gross_before_discount = round(applied_unit_price_gross * quantity, 2)
        AND discount_amount < gross_before_discount
        AND gross_after_discount = gross_before_discount - discount_amount
        AND gross_after_discount = net_amount + vat_amount
        AND net_amount = round(gross_after_discount / (1 + vat_rate_pct / 100.0), 2)
    )
);
CREATE INDEX order_line_catalog_item_idx ON order_line(catalog_item_id);
CREATE INDEX order_line_category_idx ON order_line(category_id);

-- Cross-row money and 1..100-line invariants must be checked at transaction
-- end, after an order and all of its lines have been inserted/edited together.
CREATE FUNCTION assert_order_totals() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
DECLARE
    target_order_id UUID;
    order_row sales_order%ROWTYPE;
    line_count INTEGER;
    sum_before NUMERIC;
    sum_discount NUMERIC;
    sum_net NUMERIC;
    sum_vat NUMERIC;
    sum_gross NUMERIC;
BEGIN
    IF TG_TABLE_NAME = 'sales_order' THEN
        target_order_id := NEW.id;
    ELSE
        target_order_id := CASE WHEN TG_OP = 'DELETE' THEN OLD.order_id ELSE NEW.order_id END;
    END IF;
    SELECT * INTO order_row FROM sales_order WHERE id = target_order_id;
    IF NOT FOUND THEN
        RETURN NULL; -- parent was deleted with its lines
    END IF;
    SELECT count(*), coalesce(sum(gross_before_discount), 0),
           coalesce(sum(discount_amount), 0), coalesce(sum(net_amount), 0),
           coalesce(sum(vat_amount), 0), coalesce(sum(gross_after_discount), 0)
      INTO line_count, sum_before, sum_discount, sum_net, sum_vat, sum_gross
      FROM order_line WHERE order_id = target_order_id;
    IF line_count NOT BETWEEN 1 AND 100
       OR order_row.total_before_discount <> sum_before
       OR order_row.discount_amount <> sum_discount
       OR order_row.net_amount <> sum_net
       OR order_row.vat_amount <> sum_vat
       OR order_row.gross_total <> sum_gross THEN
        RAISE EXCEPTION 'Order lines and totals do not reconcile for %', target_order_id
            USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER sales_order_totals_match_lines
    AFTER INSERT OR UPDATE ON sales_order
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION assert_order_totals();
CREATE CONSTRAINT TRIGGER order_line_totals_match_order
    AFTER INSERT OR UPDATE OR DELETE ON order_line
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION assert_order_totals();

-- A line cannot be moved to another order; draft changes replace/edit its
-- commercial contents in the owning order's service transaction.
CREATE FUNCTION guard_order_line_change() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
DECLARE
    financial_status VARCHAR(20);
BEGIN
    IF TG_OP = 'UPDATE' THEN
        IF NEW.order_id <> OLD.order_id THEN
            RAISE EXCEPTION 'Order line ownership cannot change' USING ERRCODE = '23514';
        END IF;
    END IF;
    IF TG_OP = 'INSERT' THEN
        SELECT status INTO financial_status FROM sales_order WHERE id = NEW.order_id;
    ELSE
        SELECT status INTO financial_status FROM sales_order WHERE id = OLD.order_id;
    END IF;
    IF TG_OP = 'DELETE' AND NOT FOUND THEN
        RETURN OLD; -- permitted pending-order parent delete is cascading
    END IF;
    IF financial_status IS DISTINCT FROM 'PENDING_PAYMENT' THEN
        RAISE EXCEPTION 'Only pending orders can change lines' USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'DELETE' THEN
        RETURN OLD;
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER order_line_pending_guard
    BEFORE INSERT OR UPDATE OR DELETE ON order_line
    FOR EACH ROW EXECUTE FUNCTION guard_order_line_change();

-- Commercial values freeze after payment. A later invoice migration will add
-- its own lock before document routes are released.
CREATE FUNCTION guard_sales_order_change() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.status <> 'PENDING_PAYMENT' THEN
            RAISE EXCEPTION 'Paid or refunded orders cannot be deleted' USING ERRCODE = '23514';
        END IF;
        RETURN OLD;
    END IF;
    IF OLD.status <> 'PENDING_PAYMENT' AND (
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
        RAISE EXCEPTION 'Paid or refunded order content is immutable' USING ERRCODE = '23514';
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
    RETURN NEW;
END;
$$;
CREATE TRIGGER sales_order_commercial_guard
    BEFORE UPDATE OR DELETE ON sales_order
    FOR EACH ROW EXECUTE FUNCTION guard_sales_order_change();

GRANT SELECT, INSERT, UPDATE, DELETE ON catalog_category, catalog_item,
    sales_order, order_line TO rowad_runtime;
GRANT USAGE ON SEQUENCE order_number_seq TO rowad_runtime;

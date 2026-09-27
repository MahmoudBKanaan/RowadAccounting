-- Per-line manual prices are already snapshotted in order_line.manual_price_used.
-- A mixed order has no preset order discount; the existing amount check still reconciles it.
ALTER TABLE sales_order DROP CONSTRAINT sales_order_pricing_mode_check;
ALTER TABLE sales_order ADD CONSTRAINT sales_order_pricing_mode_check
    CHECK (pricing_mode IN ('CATALOG', 'MANUAL', 'MIXED'));
ALTER TABLE sales_order DROP CONSTRAINT sales_order_manual_discount;
ALTER TABLE sales_order ADD CONSTRAINT sales_order_manual_discount
    CHECK (pricing_mode = 'CATALOG' OR discount_pct = 0);

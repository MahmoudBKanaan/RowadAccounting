-- Instruction 03.09. Flyway V009 would collide with the applied numeric V9.
-- Core KB 14.4 indexes are already in V3-V6. These complementary indexes
-- cover actor-first histories and catalog-line drill-down without replacing
-- any existing released index.
CREATE INDEX order_line_catalog_order_idx ON order_line(catalog_item_id, order_id);
CREATE INDEX order_payment_actor_paid_idx ON order_payment(confirmed_by, paid_at DESC, id);
CREATE INDEX order_refund_actor_refunded_idx ON order_refund(confirmed_by, refunded_at DESC, id);
CREATE INDEX production_task_state_ended_idx ON production_task(status, ended_at DESC, id)
    WHERE ended_at IS NOT NULL;

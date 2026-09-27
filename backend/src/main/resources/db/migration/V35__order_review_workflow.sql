-- A manual price remains a permanent commercial fact; review is an independent state.
ALTER TABLE sales_order ADD COLUMN review_status VARCHAR(20) NOT NULL DEFAULT 'NONE';
ALTER TABLE sales_order ADD COLUMN review_note VARCHAR(2000);
ALTER TABLE sales_order ADD COLUMN reviewed_by UUID REFERENCES app_user(id) ON DELETE RESTRICT;
ALTER TABLE sales_order ADD COLUMN reviewed_at TIMESTAMPTZ;
ALTER TABLE sales_order ADD CONSTRAINT sales_order_review_state CHECK (
    (NOT manual_review_required AND review_status = 'NONE') OR
    (manual_review_required AND review_status IN ('PENDING','INVESTIGATING','ACCEPTED'))
) NOT VALID;
ALTER TABLE sales_order ADD CONSTRAINT sales_order_review_metadata CHECK (
    (review_status IN ('NONE','PENDING') AND review_note IS NULL
        AND reviewed_by IS NULL AND reviewed_at IS NULL) OR
    (review_status IN ('INVESTIGATING','ACCEPTED') AND reviewed_by IS NOT NULL
        AND reviewed_at IS NOT NULL)
) NOT VALID;
CREATE INDEX sales_order_review_queue_idx ON sales_order(review_status,updated_at DESC)
    WHERE manual_review_required;

-- Decisions survive edits to an eligible draft; a reviewed order cannot be deleted.
CREATE TABLE order_review_event (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES sales_order(id) ON DELETE RESTRICT,
    actor_id UUID NOT NULL REFERENCES app_user(id) ON DELETE RESTRICT,
    action VARCHAR(20) NOT NULL CHECK (action IN ('ACCEPT','INVESTIGATE','RESET')),
    note VARCHAR(2000),
    order_version BIGINT NOT NULL CHECK (order_version >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT order_review_investigation_note CHECK
        (action <> 'INVESTIGATE' OR (note IS NOT NULL AND btrim(note) <> ''))
);
CREATE INDEX order_review_event_order_idx ON order_review_event(order_id,created_at DESC,id DESC);
GRANT SELECT, INSERT ON order_review_event TO rowad_runtime;

INSERT INTO permission (id,permission_key,name_ar,description_ar,protected_scope)
VALUES ('a7dbe230-6ed7-4a12-9918-cc71a2ecfa04','orders.review',
        'مراجعة أسعار الطلبات اليدوية','قبول السعر اليدوي أو إحالته لمزيد من التحقيق',true);
INSERT INTO role_permission (id,role_id,permission_key)
SELECT 'bd653b17-4021-4854-a970-6aa6a0ea8714',id,'orders.review'
FROM app_role WHERE code='SYSTEM_MANAGER' AND protected=true;

-- Keep this data update last: sales_order has deferred constraint triggers.
UPDATE sales_order SET review_status = 'PENDING' WHERE manual_review_required;

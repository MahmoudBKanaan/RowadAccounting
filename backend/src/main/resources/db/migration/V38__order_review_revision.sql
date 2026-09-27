-- Commercial edits and review decisions invalidate a reviewer's snapshot.
-- Invoice, payment and refund updates change the order version but do not
-- change the manual price being reviewed.
ALTER TABLE sales_order ADD COLUMN review_version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE sales_order ADD CONSTRAINT sales_order_review_version_nonnegative
    CHECK (review_version >= 0);

-- Use the existing order version as the baseline for open browser tabs during
-- rollout. New review revisions diverge from financial order revisions.
UPDATE sales_order SET review_version = version WHERE manual_review_required;

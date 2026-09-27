-- Count each saved order line once, regardless of its quantity or later order edits.
-- Separate tables keep usage updates from changing catalog versions or upgrading
-- the share locks held while pricing concurrent orders.
ALTER TABLE sales_order VALIDATE CONSTRAINT sales_order_review_state;
ALTER TABLE sales_order VALIDATE CONSTRAINT sales_order_review_metadata;

CREATE TABLE catalog_item_usage (
    catalog_item_id UUID PRIMARY KEY REFERENCES catalog_item(id) ON DELETE CASCADE,
    use_count BIGINT NOT NULL CHECK (use_count >= 0)
);

CREATE TABLE catalog_category_usage (
    category_id UUID PRIMARY KEY REFERENCES catalog_category(id) ON DELETE CASCADE,
    use_count BIGINT NOT NULL CHECK (use_count >= 0)
);

INSERT INTO catalog_item_usage(catalog_item_id,use_count)
SELECT catalog_item_id,count(*) FROM order_line GROUP BY catalog_item_id;

INSERT INTO catalog_category_usage(category_id,use_count)
SELECT category_id,count(*) FROM order_line GROUP BY category_id;

GRANT SELECT, INSERT, UPDATE ON catalog_item_usage, catalog_category_usage TO rowad_runtime;

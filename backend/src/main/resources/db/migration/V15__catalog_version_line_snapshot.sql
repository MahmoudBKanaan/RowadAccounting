-- 07.02: record the catalog version verified when a new order line is added
-- or an eligible draft line is explicitly refreshed. Existing historical
-- lines predate this field and must remain NULL: backfilling the *current*
-- catalog version would falsely describe their original sale-time state.
ALTER TABLE order_line
    ADD COLUMN catalog_version_snapshot BIGINT
        CHECK (catalog_version_snapshot IS NULL OR catalog_version_snapshot >= 0);

COMMENT ON COLUMN order_line.catalog_version_snapshot IS
    'Catalog version checked at line addition/explicit refresh; NULL only for legacy lines where original version is unknowable';

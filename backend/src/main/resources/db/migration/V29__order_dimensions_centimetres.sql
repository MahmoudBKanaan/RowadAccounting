-- Previously entered dimensions were metres. Preserve their physical size while
-- making centimetres the stored and API unit for all configured order lines.
ALTER TABLE order_line RENAME COLUMN length_m TO length_cm;
ALTER TABLE order_line RENAME COLUMN width_m TO width_cm;

UPDATE order_line
SET length_cm = length_cm * 100,
    width_cm = width_cm * 100
WHERE length_cm IS NOT NULL OR width_cm IS NOT NULL;

COMMENT ON COLUMN order_line.length_cm IS 'Entered length in centimetres; pricing converts to metres';
COMMENT ON COLUMN order_line.width_cm IS 'Entered width in centimetres; pricing converts to square metres';

-- Buyer details are captured for the external tax-invoicing workflow.
-- Existing issued documents retain their original immutable snapshots.
ALTER TABLE sales_order ADD COLUMN billing_type VARCHAR(8) NOT NULL DEFAULT 'CUSTOMER'
    CHECK (billing_type IN ('CUSTOMER', 'COMPANY'));
ALTER TABLE sales_order ADD COLUMN buyer_id_type VARCHAR(3);
ALTER TABLE sales_order ADD COLUMN buyer_id_number VARCHAR(30);
ALTER TABLE sales_order ADD COLUMN buyer_street VARCHAR(200);
ALTER TABLE sales_order ADD COLUMN buyer_building_number VARCHAR(4);
ALTER TABLE sales_order ADD COLUMN buyer_district VARCHAR(100);
ALTER TABLE sales_order ADD COLUMN buyer_city VARCHAR(100);
ALTER TABLE sales_order ADD COLUMN buyer_postal_code VARCHAR(5);
ALTER TABLE sales_order ADD COLUMN buyer_country_code VARCHAR(2);
UPDATE sales_order SET billing_type='COMPANY'
    WHERE buyer_vat_number IS NOT NULL AND btrim(buyer_vat_number) <> '';

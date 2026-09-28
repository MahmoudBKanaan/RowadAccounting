-- AA37 "اكريليك": one selected thickness applies a 2x, 2.7x or 3x
-- multiplier to the VAT-inclusive catalogue unit price before other options.
INSERT INTO catalog_option(id,catalog_item_id,position,label_ar,price_rule,price_value,group_key)
VALUES
    ('f6ba57f7-b134-4b24-a2ec-0b2b3da67006',
     '6f4b6fab-f246-5f73-a147-fc842d0e03fa',3,'هل السماكة 6مم',
     'PERCENT',100.00,'ACRYLIC_THICKNESS'),
    ('f6ba57f7-b134-4b24-a2ec-0b2b3da67008',
     '6f4b6fab-f246-5f73-a147-fc842d0e03fa',4,'هل السماكة 8مم',
     'PERCENT',170.00,'ACRYLIC_THICKNESS'),
    ('f6ba57f7-b134-4b24-a2ec-0b2b3da67010',
     '6f4b6fab-f246-5f73-a147-fc842d0e03fa',5,'هل السماكة 10مم',
     'PERCENT',200.00,'ACRYLIC_THICKNESS');

-- A cached catalogue selection must be refreshed after its available options change.
UPDATE catalog_item SET version=version+1,updated_at=clock_timestamp()
WHERE id='6f4b6fab-f246-5f73-a147-fc842d0e03fa';

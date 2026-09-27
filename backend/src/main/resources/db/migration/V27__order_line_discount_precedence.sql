-- Each configured line may use its own discount or the order-wide discount,
-- whichever is larger. The existing deferred line-total guard reconciles the
-- header discount amount with the sum of saved line amounts.
ALTER TABLE sales_order DROP CONSTRAINT sales_order_amounts;
ALTER TABLE sales_order ADD CONSTRAINT sales_order_amounts CHECK (
    total_before_discount > 0 AND discount_amount >= 0
    AND net_amount > 0 AND vat_amount >= 0
    AND gross_total > 0 AND gross_total <= 100000000.00
    AND discount_amount < total_before_discount
    AND gross_total = total_before_discount - discount_amount
    AND gross_total = net_amount + vat_amount
);

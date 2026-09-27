-- New buyer fields obey the same issue/payment lock as the existing buyer fields.
CREATE FUNCTION guard_buyer_billing_change() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF (OLD.status <> 'PENDING_PAYMENT' OR NEW.status <> 'PENDING_PAYMENT'
        OR OLD.invoice_id IS NOT NULL OR NEW.invoice_id IS NOT NULL)
       AND (NEW.billing_type IS DISTINCT FROM OLD.billing_type
        OR NEW.buyer_id_type IS DISTINCT FROM OLD.buyer_id_type
        OR NEW.buyer_id_number IS DISTINCT FROM OLD.buyer_id_number
        OR NEW.buyer_street IS DISTINCT FROM OLD.buyer_street
        OR NEW.buyer_building_number IS DISTINCT FROM OLD.buyer_building_number
        OR NEW.buyer_district IS DISTINCT FROM OLD.buyer_district
        OR NEW.buyer_city IS DISTINCT FROM OLD.buyer_city
        OR NEW.buyer_postal_code IS DISTINCT FROM OLD.buyer_postal_code
        OR NEW.buyer_country_code IS DISTINCT FROM OLD.buyer_country_code) THEN
        RAISE EXCEPTION 'Issued or paid buyer billing details are immutable'
            USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER sales_order_buyer_billing_guard BEFORE UPDATE ON sales_order
    FOR EACH ROW EXECUTE FUNCTION guard_buyer_billing_change();

ALTER TABLE product_price_adjustment_items
    ADD COLUMN previous_price_wholesale NUMERIC(12,2),
    ADD COLUMN new_price_wholesale NUMERIC(12,2),
    ADD COLUMN previous_price_retail NUMERIC(12,2),
    ADD COLUMN new_price_retail NUMERIC(12,2),
    ADD COLUMN previous_vat_rate NUMERIC(5,2),
    ADD COLUMN new_vat_rate NUMERIC(5,2);

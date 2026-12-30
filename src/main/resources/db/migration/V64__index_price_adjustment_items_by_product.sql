CREATE INDEX idx_price_adjustment_items_product
    ON product_price_adjustment_items (product_id, adjustment_id);

ALTER TABLE orders
    ADD COLUMN inventory_status VARCHAR(30) NOT NULL DEFAULT 'PENDING' AFTER payment_status,
    ADD COLUMN idempotency_key VARCHAR(128) NULL AFTER shipping_address,
    ADD COLUMN request_hash VARCHAR(64) NULL AFTER idempotency_key,
    ADD COLUMN failure_reason VARCHAR(500) NULL AFTER request_hash,
    ADD CONSTRAINT uk_orders_customer_idempotency UNIQUE (customer_id, idempotency_key),
    ADD INDEX idx_order_inventory_status (inventory_status);

ALTER TABLE order_items
    ADD COLUMN reservation_status VARCHAR(30) NOT NULL DEFAULT 'PENDING' AFTER subtotal,
    ADD CONSTRAINT uk_order_items_order_product UNIQUE (order_id, product_id),
    ADD INDEX idx_order_item_reservation_status (reservation_status);

ALTER TABLE cart_items
    ADD CONSTRAINT uk_cart_items_cart_product UNIQUE (cart_id, product_id);

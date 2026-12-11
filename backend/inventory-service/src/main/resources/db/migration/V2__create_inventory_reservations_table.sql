-- Prevent negative available or reserved stock balances at the database layer.
ALTER TABLE inventory
    ADD CONSTRAINT chk_inventory_non_negative
        CHECK (available_quantity >= 0 AND reserved_quantity >= 0);

-- Track idempotent stock reservation states to prevent duplicate reservations, releases, or deductions.
CREATE TABLE IF NOT EXISTS inventory_reservations (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    reservation_key VARCHAR(100) NOT NULL UNIQUE,
    order_id BIGINT,
    product_id BIGINT NOT NULL,
    quantity INT NOT NULL,
    status VARCHAR(20) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT chk_reservation_quantity_positive CHECK (quantity > 0),
    INDEX idx_reservations_product_id (product_id),
    INDEX idx_reservations_order_id (order_id),
    INDEX idx_reservations_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

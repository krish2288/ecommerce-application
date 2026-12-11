ALTER TABLE notifications
    MODIFY COLUMN type VARCHAR(40) NOT NULL,
    ADD COLUMN order_id BIGINT NULL AFTER customer_id,
    ADD COLUMN event_id VARCHAR(64) NULL AFTER order_id,
    ADD COLUMN logical_key VARCHAR(150) NULL AFTER event_id,
    ADD COLUMN channel VARCHAR(20) NOT NULL DEFAULT 'IN_APP' AFTER type,
    ADD COLUMN delivery_status VARCHAR(20) NOT NULL DEFAULT 'PENDING' AFTER read_status,
    ADD COLUMN attempt_count INT NOT NULL DEFAULT 0 AFTER delivery_status,
    ADD COLUMN simulated TINYINT(1) NOT NULL DEFAULT 1 AFTER attempt_count,
    ADD COLUMN failure_reason VARCHAR(500) NULL AFTER simulated,
    ADD COLUMN last_attempt_at TIMESTAMP NULL AFTER failure_reason,
    ADD COLUMN delivered_at TIMESTAMP NULL AFTER last_attempt_at,
    ADD COLUMN read_at TIMESTAMP NULL AFTER delivered_at,
    ADD COLUMN updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP AFTER created_at,
    ADD CONSTRAINT uk_notifications_logical_channel UNIQUE (logical_key, channel),
    ADD CONSTRAINT chk_notifications_attempt_non_negative CHECK (attempt_count >= 0),
    ADD INDEX idx_notifications_customer_read (customer_id, read_status),
    ADD INDEX idx_notifications_type (type),
    ADD INDEX idx_notifications_delivery_status (delivery_status),
    ADD INDEX idx_notifications_order_id (order_id);

CREATE TABLE IF NOT EXISTS processed_events (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    event_id VARCHAR(64) NOT NULL,
    topic VARCHAR(64) NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    order_id BIGINT NULL,
    processed_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_processed_events_event_id UNIQUE (event_id),
    INDEX idx_processed_events_order_id (order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS notification_delivery_attempts (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    notification_id BIGINT NOT NULL,
    attempt_number INT NOT NULL,
    channel VARCHAR(20) NOT NULL,
    status VARCHAR(20) NOT NULL,
    provider VARCHAR(50) NOT NULL,
    simulated TINYINT(1) NOT NULL DEFAULT 1,
    failure_reason VARCHAR(500) NULL,
    attempted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_attempt_notification FOREIGN KEY (notification_id) REFERENCES notifications(id) ON DELETE CASCADE,
    INDEX idx_delivery_attempts_notification_id (notification_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

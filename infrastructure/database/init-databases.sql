-- ==============================================================================
-- E-Commerce Microservices Application - Local MySQL 8.0 Initialization Template
-- ==============================================================================
-- Creates isolated per-service databases and a restricted application user.
-- Does NOT drop, modify, or reset existing databases or existing MySQL users.
--
-- IMPORTANT: Replace '<REPLACE_WITH_STRONG_LOCAL_PASSWORD>' before running,
-- or supply the password dynamically from your ignored local `.env` file.
-- NEVER commit real passwords to version control.
-- ==============================================================================

CREATE DATABASE IF NOT EXISTS ecommerce_user
    CHARACTER SET utf8mb4
    COLLATE utf8mb4_unicode_ci;

CREATE DATABASE IF NOT EXISTS ecommerce_catalog
    CHARACTER SET utf8mb4
    COLLATE utf8mb4_unicode_ci;

CREATE DATABASE IF NOT EXISTS ecommerce_inventory
    CHARACTER SET utf8mb4
    COLLATE utf8mb4_unicode_ci;

CREATE DATABASE IF NOT EXISTS ecommerce_order
    CHARACTER SET utf8mb4
    COLLATE utf8mb4_unicode_ci;

CREATE DATABASE IF NOT EXISTS ecommerce_payment
    CHARACTER SET utf8mb4
    COLLATE utf8mb4_unicode_ci;

CREATE DATABASE IF NOT EXISTS ecommerce_notification
    CHARACTER SET utf8mb4
    COLLATE utf8mb4_unicode_ci;

CREATE USER IF NOT EXISTS 'ecommerce_app'@'localhost'
    IDENTIFIED BY '<REPLACE_WITH_STRONG_LOCAL_PASSWORD>';

CREATE USER IF NOT EXISTS 'ecommerce_app'@'127.0.0.1'
    IDENTIFIED BY '<REPLACE_WITH_STRONG_LOCAL_PASSWORD>';

GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES
    ON ecommerce_user.* TO 'ecommerce_app'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES
    ON ecommerce_user.* TO 'ecommerce_app'@'127.0.0.1';

GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES
    ON ecommerce_catalog.* TO 'ecommerce_app'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES
    ON ecommerce_catalog.* TO 'ecommerce_app'@'127.0.0.1';

GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES
    ON ecommerce_inventory.* TO 'ecommerce_app'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES
    ON ecommerce_inventory.* TO 'ecommerce_app'@'127.0.0.1';

GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES
    ON ecommerce_order.* TO 'ecommerce_app'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES
    ON ecommerce_order.* TO 'ecommerce_app'@'127.0.0.1';

GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES
    ON ecommerce_payment.* TO 'ecommerce_app'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES
    ON ecommerce_payment.* TO 'ecommerce_app'@'127.0.0.1';

GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES
    ON ecommerce_notification.* TO 'ecommerce_app'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES
    ON ecommerce_notification.* TO 'ecommerce_app'@'127.0.0.1';

FLUSH PRIVILEGES;

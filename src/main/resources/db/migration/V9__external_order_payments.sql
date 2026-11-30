-- Keep a payment in its original environment across restarts and configuration changes.
-- MySQL unique indexes allow multiple NULLs for existing wallet orders.
ALTER TABLE charging_order
    ADD COLUMN payment_mode VARCHAR(10) NOT NULL DEFAULT 'wallet' AFTER pay_method,
    ADD COLUMN payment_reference CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER payment_mode,
    ADD UNIQUE KEY uk_order_payment_reference (payment_reference),
    ADD UNIQUE KEY uk_order_gateway_transaction (pay_method, payment_mode, transaction_id);

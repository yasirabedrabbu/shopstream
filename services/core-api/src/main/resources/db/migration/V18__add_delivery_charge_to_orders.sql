ALTER TABLE orders
    ADD COLUMN delivery_charge_cents BIGINT NOT NULL DEFAULT 80;

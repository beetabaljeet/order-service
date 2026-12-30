-- Closes three gaps found while drawing docs/er-diagram.md. V1 is left as it is.

-- 1. processed_events is now cleaned up by ProcessedEventCleanup. This index lets the delete by age find old rows.
CREATE INDEX idx_processed_events_processed_at ON processed_events (processed_at);

-- 2. SHA-256 of the cart a checkout was made from, stored next to its Idempotency-Key, so the same key with a
--    different cart can be refused with 422. Null for orders placed before this migration; those replay unchecked.
ALTER TABLE orders ADD COLUMN request_hash VARCHAR(64);

-- 3. Rules on order lines that only Java enforced before. quantity > 0 already exists from V1.
--    OrderService always numbers lines 1, 2, 3 and refuses negative prices, so existing rows pass these checks.
ALTER TABLE order_items
    ADD CONSTRAINT uq_order_items_order_line UNIQUE (order_id, line_no),
    ADD CONSTRAINT ck_order_items_line_no CHECK (line_no > 0),
    ADD CONSTRAINT ck_order_items_unit_price CHECK (unit_price >= 0),
    ADD CONSTRAINT ck_order_items_line_total CHECK (line_total >= 0);

-- The unique index above starts with order_id, so it also serves "items of this order". The old one is redundant.
DROP INDEX idx_order_items_order_id;

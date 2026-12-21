CREATE TABLE orders (
    id              UUID PRIMARY KEY,
    customer_id     VARCHAR(100)   NOT NULL,
    idempotency_key VARCHAR(100)   NOT NULL,
    status          VARCHAR(20)    NOT NULL,
    subtotal        NUMERIC(12, 2) NOT NULL,
    tax             NUMERIC(12, 2) NOT NULL,
    total           NUMERIC(12, 2) NOT NULL,
    reject_reason   VARCHAR(500),
    created_at      TIMESTAMPTZ    NOT NULL,
    updated_at      TIMESTAMPTZ    NOT NULL,
    version         BIGINT         NOT NULL DEFAULT 0,
    CONSTRAINT uq_orders_customer_idempotency UNIQUE (customer_id, idempotency_key),
    CONSTRAINT ck_orders_status CHECK (status IN
        ('PENDING', 'CONFIRMED', 'REJECTED', 'PROCESSING', 'SHIPPED', 'DELIVERED', 'CANCELLED'))
);

CREATE INDEX idx_orders_customer_created ON orders (customer_id, created_at DESC);

CREATE TABLE order_items (
    id              BIGSERIAL PRIMARY KEY,
    order_id        UUID           NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    line_no         INT            NOT NULL,
    catalog_item_id VARCHAR(100)   NOT NULL,
    title           VARCHAR(255),
    unit_price      NUMERIC(12, 2) NOT NULL,
    quantity        INT            NOT NULL CHECK (quantity > 0),
    line_total      NUMERIC(12, 2) NOT NULL
);

CREATE INDEX idx_order_items_order_id ON order_items (order_id);

-- Transactional outbox: written with the order change, sent to Kafka by OutboxRelay.
CREATE TABLE outbox_events (
    id             UUID PRIMARY KEY,
    topic          VARCHAR(100) NOT NULL,
    message_key    VARCHAR(100) NOT NULL,
    event_type     VARCHAR(50)  NOT NULL,
    payload        TEXT         NOT NULL,
    correlation_id VARCHAR(64),
    created_at     TIMESTAMPTZ  NOT NULL,
    published_at   TIMESTAMPTZ
);

CREATE INDEX idx_outbox_unpublished ON outbox_events (created_at, id) WHERE published_at IS NULL;

-- Event ids already handled, for idempotent consumers.
CREATE TABLE processed_events (
    event_id     VARCHAR(100) PRIMARY KEY,
    topic        VARCHAR(100) NOT NULL,
    processed_at TIMESTAMPTZ  NOT NULL
);

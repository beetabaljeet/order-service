# order-service ER diagram

The schema is defined by the scripts in `src/main/resources/db/migration/`: `V1__create_order_tables.sql` creates the
tables and `V2__close_schema_gaps.sql` adds the request hash, the `order_items` rules and the `processed_events` index.
Flyway is off by default (`FLYWAY_ENABLED=false`), so run them by hand in that order, or set `FLYWAY_ENABLED=true`
to have Flyway apply them at startup.
Hibernate runs with `ddl-auto: validate`, so the JPA entities must match it.

order-service has four tables in its own database. Only one real foreign key exists
(`order_items.order_id` → `orders.id`). Everything else that points outside a table is a
**logical reference**: an id stored as text with no database constraint.

## Diagram

```mermaid
erDiagram
    ORDERS ||--|{ ORDER_ITEMS : "has lines (FK, ON DELETE CASCADE)"
    ORDERS ||..o{ OUTBOX_EVENTS : "message_key = order id (logical)"

    CUSTOMER ||..o{ ORDERS : "customer_id = JWT sub (logical, other service)"
    CATALOG_ITEM ||..o{ ORDER_ITEMS : "catalog_item_id (logical, catalog-service)"

    ORDERS {
        uuid id PK
        varchar customer_id UK "100, NOT NULL, JWT sub"
        varchar idempotency_key UK "100, NOT NULL, Idempotency-Key header"
        varchar request_hash "64, SHA-256 of the cart, null on old rows"
        varchar status "20, NOT NULL, CHECK in OrderStatus values"
        numeric subtotal "12,2 NOT NULL"
        numeric tax "12,2 NOT NULL"
        numeric total "12,2 NOT NULL"
        varchar reject_reason "500, null unless REJECTED"
        timestamptz created_at "NOT NULL"
        timestamptz updated_at "NOT NULL"
        bigint version "NOT NULL, default 0, optimistic lock"
    }

    ORDER_ITEMS {
        bigserial id PK
        uuid order_id FK "NOT NULL"
        int line_no "NOT NULL, CHECK > 0, UNIQUE per order"
        varchar catalog_item_id "100, NOT NULL"
        varchar title "255, copied from cart"
        numeric unit_price "12,2 NOT NULL, CHECK >= 0, price at checkout"
        int quantity "NOT NULL, CHECK > 0"
        numeric line_total "12,2 NOT NULL, CHECK >= 0, unit_price x quantity"
    }

    OUTBOX_EVENTS {
        uuid id PK "also the event's eventId"
        varchar topic "100, NOT NULL"
        varchar message_key "100, NOT NULL, Kafka key = order id"
        varchar event_type "50, NOT NULL"
        text payload "NOT NULL, JSON envelope"
        varchar correlation_id "64"
        timestamptz created_at "NOT NULL"
        timestamptz published_at "null until sent to Kafka"
    }

    PROCESSED_EVENTS {
        varchar event_id PK "100, eventId of a consumed event"
        varchar topic "100, NOT NULL"
        timestamptz processed_at "NOT NULL, indexed, deleted after 14 days"
    }

    CUSTOMER {
        string sub "Keycloak user id, not stored here"
    }

    CATALOG_ITEM {
        string id "product id in catalog-service"
    }
```

Solid lines are real foreign keys. Dashed lines are logical references with no constraint.
`CUSTOMER` and `CATALOG_ITEM` live in other services and are shown only to explain where those ids
come from. `PROCESSED_EVENTS` stands alone: it holds ids of events from catalog-service
(`item.reserved`, `item.rejected`), not rows of this database.

## Tables

### `orders`

One row per checkout. Entity: `model/Order`.

| Column | Type | Notes |
|---|---|---|
| `id` | `UUID` | PK, generated in `OrderService.placeOrder` |
| `customer_id` | `VARCHAR(100)` | JWT `sub` of the caller. Logical reference to the customer (Keycloak / customer-service) |
| `idempotency_key` | `VARCHAR(100)` | From the `Idempotency-Key` header (1 to 100 chars) |
| `request_hash` | `VARCHAR(64)` | SHA-256 hex of the cart the order was made from (`service/RequestHash`: product ids and quantities, sorted; prices left out). `NULL` for orders placed before V2 |
| `status` | `VARCHAR(20)` | `OrderStatus` enum stored as a string, guarded by `ck_orders_status` |
| `subtotal`, `tax`, `total` | `NUMERIC(12,2)` | `total = subtotal + tax`, worked out in `Order.addItem` |
| `reject_reason` | `VARCHAR(500)` | Set only when catalog rejects the reservation |
| `created_at`, `updated_at` | `TIMESTAMPTZ` | |
| `version` | `BIGINT` | JPA `@Version`, optimistic locking for concurrent status changes |

Constraints and indexes:

- `uq_orders_customer_idempotency UNIQUE (customer_id, idempotency_key)`: a repeated checkout with the same key returns the existing order, and two copies of the same request racing each other can't both insert. If the repeat's cart has a different `request_hash`, it gets **422** (`IdempotencyKeyReusedException`) instead of the old order. An empty cart (cleared after confirmation), an unreachable cart service, or a `NULL` hash still replays the order.
- `ck_orders_status`: status must be one of `PENDING, CONFIRMED, REJECTED, PROCESSING, SHIPPED, DELIVERED, CANCELLED`.
- `idx_orders_customer_created (customer_id, created_at DESC)`: serves "my orders, newest first".

Status lifecycle (enforced in `OrderStatus.canMoveTo`, not in the database):

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> CONFIRMED : item.reserved
    PENDING --> REJECTED : item.rejected
    PENDING --> CANCELLED : cancel
    CONFIRMED --> PROCESSING
    CONFIRMED --> CANCELLED : cancel
    PROCESSING --> SHIPPED
    SHIPPED --> DELIVERED
    REJECTED --> [*]
    CANCELLED --> [*]
    DELIVERED --> [*]
```

### `order_items`

The lines of an order, copied from the cart at checkout so later price changes don't alter the order.
Entity: `model/OrderItem` (`@ManyToOne` to `Order`; `Order` has `@OneToMany(cascade = ALL, orphanRemoval = true)`).

| Column | Type | Notes |
|---|---|---|
| `id` | `BIGSERIAL` | PK (`GenerationType.IDENTITY`) |
| `order_id` | `UUID` | FK → `orders.id`, `ON DELETE CASCADE` |
| `line_no` | `INT` | 1, 2, 3 … in cart order; the entity loads items ordered by it. `CHECK (line_no > 0)` |
| `catalog_item_id` | `VARCHAR(100)` | Product id from catalog-service. Logical reference, no FK |
| `title` | `VARCHAR(255)` | Snapshot of the product title, nullable |
| `unit_price` | `NUMERIC(12,2)` | Price at checkout. `CHECK (unit_price >= 0)` |
| `quantity` | `INT` | `CHECK (quantity > 0)` |
| `line_total` | `NUMERIC(12,2)` | `unit_price × quantity`. `CHECK (line_total >= 0)` |

Constraints and indexes:

- `uq_order_items_order_line UNIQUE (order_id, line_no)`: one order can't have two lines with the same number. Its index starts with `order_id`, so it also serves "items of this order" (V2 dropped the old `idx_order_items_order_id`).
- `ck_order_items_line_no`, `ck_order_items_unit_price`, `ck_order_items_line_total`, and `quantity > 0` from V1: the database now refuses negative prices and zero quantities, not only `OrderService`.

Relationship: one order has one or more items (an empty cart is refused with `EmptyCartException`, so an order never has zero lines).

### `outbox_events`

Transactional outbox. A row is written in the same transaction as the order change it describes,
then `OutboxRelay` sends it to Kafka and sets `published_at`. Entity: `outbox/OutboxEvent`.

| Column | Type | Notes |
|---|---|---|
| `id` | `UUID` | PK, also the `eventId` inside the payload |
| `topic` | `VARCHAR(100)` | `order.created`, `order.confirmed` or `order.status-changed` |
| `message_key` | `VARCHAR(100)` | Kafka message key. Always the order id today, so events for one order stay in order on one partition. Logical reference to `orders.id`, no FK |
| `event_type` | `VARCHAR(50)` | See `messaging/OrderEvents` |
| `payload` | `TEXT` | JSON envelope: `eventId`, `eventType`, `occurredAt` plus the event body ([event-contracts.md](event-contracts.md)) |
| `correlation_id` | `VARCHAR(64)` | From the request's correlation id, nullable |
| `created_at` | `TIMESTAMPTZ` | |
| `published_at` | `TIMESTAMPTZ` | `NULL` until sent |

Index: `idx_outbox_unpublished (created_at, id) WHERE published_at IS NULL`, a partial index so the relay finds unsent rows quickly.
Published rows older than `app.outbox.retention` (default 7 days) are deleted by a scheduled cleanup.

### `processed_events`

Ids of Kafka events this service already handled, so a redelivered `item.reserved` or `item.rejected`
changes nothing the second time. Entity: `messaging/ProcessedEvent`. Written by `ReservationResultService`
in the same transaction as the order update.

| Column | Type | Notes |
|---|---|---|
| `event_id` | `VARCHAR(100)` | PK, the `eventId` from catalog-service's event |
| `topic` | `VARCHAR(100)` | Topic it came from |
| `processed_at` | `TIMESTAMPTZ` | |

Index: `idx_processed_events_processed_at (processed_at)`, used by the cleanup.
`messaging/ProcessedEventCleanup` deletes ids older than `app.processed-events.retention` (default 14 days,
`PROCESSED_EVENTS_RETENTION`) every night at 03:30 (`PROCESSED_EVENTS_CLEANUP_CRON`). Kafka redelivers within
minutes or hours, so 14 days is far past any redelivery, and an old event that came back anyway is ignored
because its order is no longer `PENDING`.

## Data owned by other services

| Column | Points to | Owner |
|---|---|---|
| `orders.customer_id` | the signed-in user (`sub` claim) | Keycloak, with the shop profile in customer-service |
| `order_items.catalog_item_id` | a product | catalog-service |
| `processed_events.event_id` | an event on `item.reserved` / `item.rejected` | catalog-service |

These are stored as plain text with no foreign key, because each service owns its own database.

# Order service event contracts

All events are JSON strings on Kafka, keyed by `orderId`, so every event for one order lands on the same
partition and is read in order. Every event order service publishes has this envelope:

| Field | Type | Meaning |
|---|---|---|
| `eventId` | UUID string | Unique id. Consumers save it and skip events they have already handled. |
| `eventType` | string | `OrderCreated`, `OrderConfirmed` or `OrderStatusChanged` (also sent as the `eventType` header) |
| `occurredAt` | ISO-8601 instant | When order service wrote the event to its outbox |

The `X-Correlation-Id` header carries the id of the HTTP request that caused the event.
Delivery is at least once (outbox relay), so consumers must be idempotent.

## Published by order service

### `order.created` — consumed by catalog service

Written in the same transaction as the PENDING order. Catalog reserves stock for every line, all or nothing,
then answers on `item.reserved` or `item.rejected`.

```json
{
  "eventId": "0b7c…", "eventType": "OrderCreated", "occurredAt": "2026-12-21T10:00:00Z",
  "orderId": "6f1e…",
  "customerId": "cust-42",
  "items": [
    { "catalogItemId": "cornflakes", "quantity": 2, "unitPrice": 2.52 },
    { "catalogItemId": "weetabix",   "quantity": 1, "unitPrice": 9.98 }
  ],
  "total": 16.90
}
```

### `order.confirmed` — consumed by cart service

Sent when catalog has reserved the stock. Cart service removes these items from the customer's cart
(`cart:user:{customerId}`). Order service never touches cart data itself.

```json
{
  "eventId": "…", "eventType": "OrderConfirmed", "occurredAt": "…",
  "orderId": "6f1e…",
  "customerId": "cust-42",
  "items": [ { "catalogItemId": "cornflakes", "quantity": 2, "unitPrice": 2.52 } ]
}
```

### `order.status-changed` — consumed by catalog service (and anyone who tracks orders)

Every other change: REJECTED, CANCELLED, PROCESSING, SHIPPED, DELIVERED.
On `to: CANCELLED` catalog releases the stock it reserved for the order. If `item.reserved` arrives after the
order was cancelled, order service sends `CANCELLED` again (`from` and `to` both CANCELLED) so the late
reservation is released too.

```json
{
  "eventId": "…", "eventType": "OrderStatusChanged", "occurredAt": "…",
  "orderId": "6f1e…",
  "customerId": "cust-42",
  "from": "PENDING",
  "to": "REJECTED",
  "reason": "weetabix out of stock",
  "items": [ { "catalogItemId": "weetabix", "quantity": 1, "unitPrice": 9.98 } ]
}
```

## Consumed by order service (published by catalog service)

### `item.reserved`

```json
{ "eventId": "res-…", "orderId": "6f1e…" }
```

PENDING → CONFIRMED, then `order.confirmed` is sent. Ignored for orders that are already CONFIRMED or later.

### `item.rejected`

```json
{ "eventId": "rej-…", "orderId": "6f1e…", "reason": "weetabix out of stock" }
```

PENDING → REJECTED with the reason, then `order.status-changed` is sent. Ignored if the order is no longer PENDING.

Both need `eventId` and a UUID `orderId`. Events without them, or that aren't JSON, go straight to
`<topic>.DLT`. Other failures are retried 1s, 2s, 4s, 8s, then go to the DLT.

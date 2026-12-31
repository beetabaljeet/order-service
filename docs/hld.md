# order-service: high-level design

Based on `beetabaljeet/order-service` main at `7412966` (PR #5 merged, Dec 31, 2026).
Everything here is read from the code, `k8s/` and `docs/event-contracts.md`, except where marked **(inferred)**.

## 1. Component diagram

Colors: blue = callers, purple = security, green = order-service code, teal = scheduled jobs, orange = other services, gray = data stores, pink = Kafka topics. Numbers on the arrows match the list under the diagram.

```mermaid
flowchart LR
    subgraph CALLERS["Callers"]
        direction TB
        WEB["Web app / Postman"]
        GW["api-gateway :8090"]
    end

    KC["Keycloak<br/>realm shop"]

    subgraph OS["order-service :8084 (3 to 6 pods)"]
        direction TB
        SEC["Security filter<br/>JWT check, role admin"]
        API["OrderController<br/>4 /orders endpoints"]
        SVC["OrderService<br/>checkout, get, list, status"]
        CRE["OrderCreator<br/>one write tx"]
        QRY["OrderQueryService<br/>read-only tx"]
        CC["CartClient<br/>@HttpExchange"]
        CACHE["OrderCache"]
        CONS["Kafka consumer<br/>catalog replies"]
        RES["ReservationResultService<br/>one tx per event"]
        RELAY["OutboxRelay<br/>every 500 ms"]
        CLEAN["Nightly cleanup<br/>03:00 outbox, 03:30 events"]
    end

    subgraph DATA["Data stores"]
        direction TB
        PG[("Postgres<br/>orders, order_items,<br/>outbox_events, processed_events")]
        RD[("Redis<br/>order:{id}, 10 min")]
    end

    CART["cart-service"]

    subgraph KAFKA["Kafka topics"]
        direction TB
        T1>"order.created"]
        T2>"order.confirmed"]
        T3>"order.status-changed"]
        T4>"item.reserved"]
        T5>"item.rejected"]
    end

    CAT["catalog-service"]
    CARTC["cart-service<br/>clears bought items"]

    WEB -->|"1 HTTPS + JWT"| GW
    GW -->|"2 /orders"| SEC
    SEC -.->|"3 public keys"| KC
    SEC --> API
    API -->|"4"| SVC
    SVC -->|"5 GET /cart"| CC
    CC -->|"5"| CART
    SVC -->|"6 save"| CRE
    SVC -->|"7 reads"| QRY
    CRE -->|"6 order + items + outbox row"| PG
    QRY --> PG
    SVC -->|"8 cache"| CACHE
    CACHE --> RD
    RELAY -->|"9 unsent rows"| PG
    RELAY -->|"10 publish"| T1
    RELAY --> T2
    RELAY --> T3
    T1 -->|"11"| CAT
    CAT -->|"12"| T4
    CAT --> T5
    T4 -->|"13"| CONS
    T5 --> CONS
    CONS --> RES
    RES -->|"14 status + outbox + event id"| PG
    T2 -->|"15"| CARTC
    T3 -->|"16 release stock on cancel"| CAT
    CLEAN -->|"17 delete old rows"| PG

    classDef caller fill:#dbeafe,stroke:#2563eb,color:#1e3a8a
    classDef security fill:#ede9fe,stroke:#7c3aed,color:#4c1d95
    classDef app fill:#dcfce7,stroke:#16a34a,color:#14532d
    classDef job fill:#ccfbf1,stroke:#0d9488,color:#134e4a
    classDef ext fill:#ffedd5,stroke:#ea580c,color:#7c2d12
    classDef store fill:#e5e7eb,stroke:#4b5563,color:#111827
    classDef topic fill:#fce7f3,stroke:#db2777,color:#831843

    class WEB,GW caller
    class KC,SEC security
    class API,SVC,CRE,QRY,CC,CACHE,CONS,RES app
    class RELAY,CLEAN job
    class CART,CAT,CARTC ext
    class PG,RD store
    class T1,T2,T3,T4,T5 topic

    style OS fill:#f0fdf4,stroke:#16a34a
    style CALLERS fill:#eff6ff,stroke:#2563eb
    style DATA fill:#f9fafb,stroke:#4b5563
    style KAFKA fill:#fdf2f8,stroke:#db2777
```

What each numbered arrow does:

1. The web app sends a request with a Keycloak access token to the api-gateway (inferred from the api-gateway project).
2. The gateway routes `/orders` to order-service on port 8084 (inferred, same source).
3. The security filter checks the JWT with Keycloak's public keys, fetched once and picked by kid. Realm role `admin` becomes `ROLE_admin`.
4. The controller hands the call to `OrderService`.
5. Checkout reads the cart from cart-service over HTTP, forwarding the token. No database transaction is open during this call.
6. `OrderCreator` saves the PENDING order, its items and the `order.created` outbox row in one transaction.
7. Idempotency-key lookups and order reads use the read-only `OrderQueryService`.
8. `GET /orders/{id}` checks Redis first. Writes and evictions happen after the commit.
9. The outbox relay locks unsent rows (`FOR UPDATE`), 100 at a time.
10. It publishes them to Kafka, keyed by order id, then marks them sent.
11. catalog-service reads `order.created` and tries to reserve the stock.
12. catalog-service answers on `item.reserved` or `item.rejected`.
13. The consumer reads the answer (retries 1, 2, 4, 8 s, then dead-letter topic).
14. One transaction saves the event id in `processed_events`, sets CONFIRMED or REJECTED, and writes the next outbox row.
15. cart-service reads `order.confirmed` and clears the bought items.
16. catalog-service reads `order.status-changed` and releases stock when an order is cancelled.
17. Nightly jobs delete sent outbox rows older than 7 days and processed event ids older than 14 days.

## 2. Checkout sequence (POST /orders)

```mermaid
sequenceDiagram
    autonumber
    participant C as Client (via api-gateway)
    participant OC as OrderController
    participant OS as OrderService (no tx)
    participant Q as OrderQueryService (read-only tx)
    participant CS as cart-service
    participant CR as OrderCreator (tx)
    participant DB as Postgres
    participant R as OutboxRelay (every 500 ms)
    participant K as Kafka
    participant CAT as catalog-service

    C->>OC: POST /orders, Bearer JWT, Idempotency-Key
    OC->>OS: placeOrder(sub, key, token)
    OS->>Q: findByIdempotencyKey(customer, key)
    alt key already used
        Q-->>OS: stored order + request_hash
        OS->>CS: GET /cart (re-check same cart)
        OS-->>C: 202 same order, Idempotent-Replayed: true<br/>(422 if the cart hash differs)
    else new key
        OS->>CS: GET /cart (token forwarded, no DB connection held)
        CS-->>OS: items, prices, tax
        OS->>OS: check items, SHA-256 request hash
        OS->>CR: create(...)
        CR->>DB: INSERT orders (PENDING) + order_items + outbox_events (order.created) in one commit
        alt unique (customer_id, key) violated by a parallel request
            DB-->>CR: rolled back
            OS->>Q: look up the winner's order, replay it
        end
        CR-->>OS: order (cached in Redis after commit)
        OS-->>C: 202 Accepted, Location /orders/{id}, status PENDING
    end
    R->>DB: SELECT unsent ... FOR UPDATE
    R->>K: order.created (key = orderId)
    R->>DB: mark published
    K->>CAT: order.created
    CAT->>K: item.reserved or item.rejected
    K->>OS: consumer: processed_events + status CONFIRMED / REJECTED + outbox row, one tx
    Note over OS,K: CONFIRMED -> order.confirmed (cart-service clears items)<br/>REJECTED -> order.status-changed
```

## 3. Order status

```mermaid
stateDiagram-v2
    [*] --> PENDING: POST /orders
    PENDING --> CONFIRMED: item.reserved
    PENDING --> REJECTED: item.rejected
    PENDING --> CANCELLED: customer PATCH
    CONFIRMED --> CANCELLED: customer PATCH
    CONFIRMED --> PROCESSING: admin PATCH
    PROCESSING --> SHIPPED: admin PATCH
    SHIPPED --> DELIVERED: admin PATCH
```

CONFIRMED and REJECTED come only from catalog's events. Every other change publishes `order.status-changed`; catalog releases stock on CANCELLED. If `item.reserved` arrives after a cancel, order-service sends CANCELLED again so catalog releases the late hold.

## 4. Key design points

- **Sync vs async:** the only synchronous dependency is cart-service (`GET /cart`, 2s connect / 3s read timeout). Catalog is reached only through Kafka (saga: order.created -> item.reserved / item.rejected).
- **Transactional outbox:** no `kafkaTemplate.send` inside business code. Events are rows in `outbox_events`, written in the same commit as the order change; `OutboxRelay` sends them at least once, keyed by orderId, producer `acks=all`, idempotent.
- **Idempotency:** HTTP side by `Idempotency-Key` + unique `(customer_id, idempotency_key)` + `request_hash` (422 on a different cart). Kafka side by `processed_events` (eventId saved in the same tx as the change).
- **Transactions per use case:** checkout has no outer tx (HTTP call outside any DB connection), `OrderCreator` owns the single write tx, `OrderQueryService` is read-only, `changeStatus` and each consumer handler are one tx.
- **Security:** OAuth2 resource server for Keycloak realm `shop`; token `sub` = customer id; customers see only their own orders; PROCESSING / SHIPPED / DELIVERED need realm role `admin`. Only `/orders/**` and health/info are open to requests; everything else is denied.
- **Cache:** Redis read-through for `GET /orders/{id}`; down Redis falls back to Postgres and is left out of the readiness probe.
- **Errors on consumers:** retry 1s, 2s, 4s, 8s (15s max), then a dead-letter topic; malformed events go straight to the dead-letter topic.
- **Ordering:** relay locks unsent rows `FOR UPDATE`, so with 3 pods only one relay sends at a time and events for one order reach Kafka in the order written.

## 5. Deployment (k8s/ folder)

- Deployment `order-service`: 3 replicas, rolling update (maxUnavailable 0, maxSurge 1), one pod per zone (topology spread), 512Mi request / 768Mi limit, startup / liveness / readiness probes on actuator, 10s preStop sleep, graceful shutdown.
- HPA 3 to 6 pods on 70% CPU (kept at or below the item.reserved partitions). PDB minAvailable 2. ClusterIP Service port 80 -> 8084.
- ConfigMap points at RDS Postgres, ElastiCache Redis, a 3-broker Kafka, `http://cart-service`, Keycloak `https://auth.example.com/realms/shop`; topics 6 partitions, 3 replicas. Secrets in `order-service-secrets`.
- Flyway is off by default (`FLYWAY_ENABLED=false`); the k8s ConfigMap does not set it, so tables must be created by hand there.

## 6. Inferred, not in this repo

- The api-gateway (port 8090) routing `/orders` to order-service, and the web app as a caller, come from the api-gateway project, not this code.
- Which services consume each topic comes from `docs/event-contracts.md`; the code here only publishes them.

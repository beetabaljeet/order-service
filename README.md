# order-service

Spring Boot 3.5, Java 21. Takes orders at checkout from the customer's cart, saves them with a transactional
outbox, and follows catalog's stock reservation through Kafka.

## Where it sits in the design

```
App ─▶ CDN + WAF ─▶ API gateway (Keycloak token checked) ─▶ order-service (3 pods on EKS)
                                                             │  GET /cart (customer's token)
                                                             ├────────────▶ cart-service ─ Redis (carts)
                                                             ├─ Order DB (Postgres): orders + outbox
                                                             ├─ Redis: order:{id} read cache
                                                             └─ Kafka: order.created ▶ catalog
                                                                       item.reserved / item.rejected ◀ catalog
                                                                       order.confirmed ▶ cart (clears bought items)
```

- **Keycloak tokens only.** Order service is an OAuth2 resource server for Keycloak realm `shop`
  (`KEYCLOAK_ISSUER_URI`, default `http://localhost:8180/realms/shop`): RS256 signature with the realm's public
  keys, expiry, and an `iss` equal to that address. The token's subject is the customer id. Guests get 401 and
  the app sends them to sign in, then repeats the same request. Cart service checks the same realm, so the token
  forwarded at checkout is accepted there too.
- **Admins = realm role `admin`.** `KeycloakRealmRoleConverter` turns `realm_access.roles` into `ROLE_<role>` and
  keeps scopes as `SCOPE_<scope>`. Moving an order to PROCESSING, SHIPPED or DELIVERED needs `ROLE_admin`, the same
  role the api-gateway checks (`ADMIN_ROLE` changes the role name). The old scope `orders.admin` no longer counts.
- **Checkout.** `POST /orders` with an `Idempotency-Key` header reads the items from cart service `GET /cart`,
  forwarding the customer's token. In one transaction it saves the order as PENDING and an `order.created`
  outbox row, then answers **202** with the order and its `Location`. The same key again returns the same
  order (`Idempotent-Replayed: true`), so a double tap makes one order. A hash of the cart (product ids and
  quantities) is stored with the key, and the same key with a different cart gets **422**. An empty cart
  (already cleared after confirmation) or an unreachable cart service still replays the order.
- **Outbox relay.** A scheduled poller sends unsent outbox rows to Kafka, keyed by order id, and marks them sent.
  `FOR UPDATE` lets only one of the 3 pods send at a time, so events for one order keep their order.
- **Reservation results.** `item.reserved` sets CONFIRMED and sends `order.confirmed`, which cart service uses to
  clear the bought items. `item.rejected` sets REJECTED with the reason. Consumers are idempotent
  (`processed_events`), and bad events go to `<topic>.DLT`. Handled event ids are deleted after 14 days
  (`PROCESSED_EVENTS_RETENTION`).
- **Reads.** `GET /orders/{id}` reads Redis first (`order:{id}`, 10 minute TTL) and falls back to Order DB.
  The entry is removed after every status change. If Redis is down, reads go to the database.
- Order service no longer reads or writes cart data, and no longer keeps local copies of customers and prices:
  the customer comes from the token and the prices from the cart at checkout.

Event payloads: [docs/event-contracts.md](docs/event-contracts.md). Database tables: [docs/er-diagram.md](docs/er-diagram.md). High-level design: [docs/hld.md](docs/hld.md).

## API

| Method | Path | Who | Result |
|---|---|---|---|
| POST | `/orders` + `Idempotency-Key` header | customer | 202, PENDING order from the cart |
| GET | `/orders/{id}` | owner | 200, or 404 for someone else's order |
| GET | `/orders?page=0&size=20` | customer | the customer's orders, newest first |
| PATCH | `/orders/{id}/status` `{"status":"CANCELLED"}` | owner | cancel a PENDING or CONFIRMED order |
| PATCH | `/orders/{id}/status` `{"status":"PROCESSING"}` | realm role `admin` | PROCESSING, then SHIPPED, then DELIVERED |
| GET | `/actuator/health/liveness`, `/readiness` | anyone | Kubernetes probes |

Status flow: `PENDING → CONFIRMED → PROCESSING → SHIPPED → DELIVERED`, `PENDING → REJECTED`,
`PENDING or CONFIRMED → CANCELLED`. CONFIRMED and REJECTED come only from catalog's events (422 through the API).
Errors are problem details: 400 bad or missing header, 401 no token, 403 not allowed, 404, 409 invalid move,
422 empty cart, 503 cart service unavailable.

### Cart service contract

`GET {CART_SERVICE_URL}/cart` with the customer's `Authorization: Bearer …` header, answering

```json
{ "items": [ { "product": "cornflakes", "title": "Corn Flakes", "unitPrice": 2.52, "quantity": 2 } ],
  "subtotal": 5.04, "tax": 0.63, "total": 5.67 }
```

`product` is the catalog item id. This is the shape cart-service's `new-design` branch returns; it reads the user
from the same Keycloak token and consumes `order.confirmed`.

The call is a Spring HTTP interface (`CartApi`, `@HttpExchange` + `@GetExchange`), built by
`HttpServiceProxyFactory` on the `cartRestClient` bean, so it keeps that client's base URL and connect/read
timeouts (`CART_CONNECT_TIMEOUT` 2s, `CART_READ_TIMEOUT` 3s). A `RestClient` interceptor copies `X-Correlation-Id`
onto the call. `CartClient` wraps `CartApi` and turns any error or empty body into a 503.

## Transactions

Set per use case, not per class. `TransactionBoundariesTest` checks each boundary through the Spring proxies.

| Use case | Where | Transaction | Why |
|---|---|---|---|
| Checkout, as a whole | `OrderService.placeOrder` | none | The cart HTTP call must not hold a DB connection, and a duplicate key can only be turned into a replay after the failed transaction has rolled back. |
| Idempotency-Key lookup, order reads, order list | `OrderQueryService` | class-level `readOnly = true` | Short read, no dirty checking or flush; Redis and cart calls stay outside. |
| Save order + items + `order.created` outbox row | `OrderCreator.create` | `REQUIRED`, read-write | All or nothing. Its own bean so the call goes through the proxy (no self-call trap). All failures are unchecked, so the default rollback rule covers them. |
| Write an outbox row | `OutboxWriter.add` | `MANDATORY` | An event is only ever saved with the change it describes; called without a transaction it fails. |
| Status change through the API | `OrderService.changeStatus` | `REQUIRED`, read-write | Status (dirty checking) and `order.status-changed` row commit together; a refused move rolls back. Cache evicted after commit. |
| `item.reserved` / `item.rejected` | `ReservationResultService` | `REQUIRED`, read-write | `processed_events` row, status change and outbox row in one commit, so a redelivery is skipped. An event that no longer applies returns normally and commits, so no `noRollbackFor` is needed. |
| Send outbox to Kafka | `OutboxRelay.publishPending` | `REQUIRED`, read-write | Rows stay locked `FOR UPDATE` while they are sent and are marked sent only if Kafka took them. Kafka is never called inside an order transaction. |
| Cleanups | `OutboxRelay.deleteOldPublished`, `ProcessedEventCleanup` | `REQUIRED` | Bulk `DELETE` needs a transaction. |

No `REQUIRES_NEW` is used: nothing here must commit while its caller rolls back. If a checkout-attempt audit is
added later, that is the place for it, keeping in mind that it takes a second pooled connection per checkout.

## Run it locally

```bash
docker compose up -d                                   # Postgres, Redis, Kafka
mvn spring-boot:run -Dspring-boot.run.profiles=local   # port 8084, cart service expected on 8080
```

Flyway is off by default, so create the tables first by running `src/main/resources/db/migration/V1__create_order_tables.sql`
and then `V2__close_schema_gaps.sql` against the database, or start once with `FLYWAY_ENABLED=true` to let
Flyway apply them.

Tokens come from Keycloak, realm `shop` on http://localhost:8180, the same one the api-gateway uses (start it as
the api-gateway README says; its `keycloak/shop-realm.json` has the users `customer1` and `admin1`). The service
reads Keycloak's keys on the first request that brings a token, so it starts even when Keycloak isn't up yet; until
it is, calls get 401. The `local` profile no longer accepts the old shared HS256 test token. Never use it in EKS.

`postman/collection-api.json` gets `customer1`'s token from Keycloak itself in a pre-request script (password grant,
local testing only) and uses it for both cart-service and order-service.

If this service runs inside Docker or Kubernetes and reaches Keycloak by another name than the one in the tokens'
`iss`, keep `KEYCLOAK_ISSUER_URI` as the public address and also set
`SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWKSETURI` to the realm's certs URL by the inside name, for example
`http://keycloak:8080/realms/shop/protocol/openid-connect/certs`.

## Tests

```bash
mvn test      # unit and web tests, no Docker needed
mvn verify    # also OrderFlowIT: real Postgres, Kafka and Redis through Testcontainers (needs Docker)
```

`mvn test` needs no Keycloak. `TestTokens` signs RS256 tokens shaped like Keycloak's (`iss`, `sub`,
`realm_access.roles`, `scope`) with a key made for the test run, and `TestJwtDecoderConfig` trusts only that key and
the realm's issuer. `KeycloakTokenTest` sends them through the real security chain: the customer id taken from
`sub`, the admin role passed on as admin, the old `orders.admin` scope refused, and 401 for expired, forged,
other-realm and old HS256 tokens.

## Kubernetes

`k8s/` has the Deployment (3 replicas spread over zones, startup, liveness and readiness probes on Actuator,
preStop delay and graceful shutdown), ClusterIP Service, HPA, PodDisruptionBudget, ConfigMap and an example Secret.
Build the image with `mvn clean package && docker build -t order-service:1.0.0 .`.

## Configuration

| Env var | Default |
|---|---|
| `SERVER_PORT` | 8084 |
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | `jdbc:postgresql://localhost:5432/orderdb`, `order_user`, none |
| `FLYWAY_ENABLED` | false (set true to let Flyway apply `db/migration` at startup) |
| `REDIS_HOST`, `REDIS_PORT` | localhost, 6379 |
| `KAFKA_BOOTSTRAP_SERVERS` | localhost:9092 |
| `CART_SERVICE_URL` | http://cart-service |
| `KEYCLOAK_ISSUER_URI` | http://localhost:8180/realms/shop |
| `ADMIN_ROLE` | admin |
| `OUTBOX_POLL_INTERVAL_MS`, `OUTBOX_BATCH_SIZE` | 500, 100 |
| `ORDER_CACHE_TTL` | 10m |
| `ORDER_TOPIC_PARTITIONS`, `ORDER_TOPIC_REPLICAS` | 3, 1 |

## Known limits

- An order that catalog never answers stays PENDING. A timeout job that cancels old PENDING orders is a next step.
- One currency is assumed.
- The cart is read at checkout and not locked, so a change in another tab during checkout isn't in the order.

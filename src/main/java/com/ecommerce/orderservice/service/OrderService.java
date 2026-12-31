package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.client.CartClient;
import com.ecommerce.orderservice.client.CartItem;
import com.ecommerce.orderservice.client.CartSnapshot;
import com.ecommerce.orderservice.config.AppProperties;
import com.ecommerce.orderservice.exception.CartUnavailableException;
import com.ecommerce.orderservice.exception.EmptyCartException;
import com.ecommerce.orderservice.exception.IdempotencyKeyReusedException;
import com.ecommerce.orderservice.exception.OrderNotFoundException;
import com.ecommerce.orderservice.exception.StatusNotSettableException;
import com.ecommerce.orderservice.messaging.OrderEvents;
import com.ecommerce.orderservice.model.Order;
import com.ecommerce.orderservice.model.OrderResponse;
import com.ecommerce.orderservice.model.OrderStatus;
import com.ecommerce.orderservice.model.PageResponse;
import com.ecommerce.orderservice.model.PlaceOrderResult;
import com.ecommerce.orderservice.outbox.OutboxWriter;
import com.ecommerce.orderservice.repository.OrderRepository;
import com.ecommerce.orderservice.service.OrderQueryService.StoredOrder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

/**
 * Order use cases. Transactions are set per method, not on the class:
 * <ul>
 *   <li>{@link #placeOrder} has none. It reads the cart over HTTP, which must not hold a database connection, and it
 *       catches a duplicate-key failure, which it can only do once the failed transaction has been rolled back.
 *       The reads go through {@link OrderQueryService} (read-only) and the write through {@link OrderCreator}.</li>
 *   <li>{@link #getOrder} has none either: a Redis hit needs no connection; a miss reads through
 *       {@link OrderQueryService}.</li>
 *   <li>{@link #changeStatus} is one read-write transaction: the status change and its outbox row commit together.</li>
 * </ul>
 */
@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository orders;
    private final OrderQueryService queries;
    private final OrderCreator creator;
    private final CartClient cartClient;
    private final OutboxWriter outbox;
    private final OrderCache cache;
    private final AppProperties properties;
    private final Clock clock;

    public OrderService(OrderRepository orders, OrderQueryService queries, OrderCreator creator, CartClient cartClient,
                        OutboxWriter outbox, OrderCache cache, AppProperties properties, Clock clock) {
        this.orders = orders;
        this.queries = queries;
        this.creator = creator;
        this.cartClient = cartClient;
        this.outbox = outbox;
        this.cache = cache;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Checkout. A repeated Idempotency-Key returns the order already made for it, as long as it is for the same cart
     * (see {@link RequestHash}); the same key with a different cart is refused with 422. Otherwise the items come from
     * cart service, and the PENDING order and its order.created outbox row are saved in one transaction.
     * The cart is not changed here: cart service clears the bought items when it reads order.confirmed.
     *
     * <p>No {@code @Transactional} here, on purpose. Steps, each with its own transaction or none:
     * <ol>
     *   <li>look the key up: short read-only transaction ({@link OrderQueryService});</li>
     *   <li>read and check the cart: no transaction, so a slow cart service holds no database connection;</li>
     *   <li>save order + outbox row: one read-write transaction ({@link OrderCreator});</li>
     *   <li>if that failed on the unique key, it is already rolled back, and a new read-only lookup finds the
     *       winner's order to replay. Inside the failed transaction that lookup could not run.</li>
     * </ol>
     */
    public PlaceOrderResult placeOrder(String customerId, String idempotencyKey, String bearerToken) {
        Optional<StoredOrder> existing = queries.findByIdempotencyKey(customerId, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), bearerToken);
        }

        CartSnapshot cart = cartClient.getCart(bearerToken);
        if (cart.isEmpty()) {
            throw new EmptyCartException();
        }
        checkItems(cart);
        String requestHash = RequestHash.of(cart);

        try {
            OrderResponse created = creator.create(customerId, idempotencyKey, requestHash, cart);
            log.info("Order {} placed for customer {} with {} items", created.id(), customerId, created.items().size());
            return new PlaceOrderResult(created, false);
        } catch (DataIntegrityViolationException e) {
            // Two requests with the same key raced; the other one won, so return its order if it was for the same cart.
            return queries.findByIdempotencyKey(customerId, idempotencyKey)
                    .map(order -> sameRequestOrRefuse(order, requestHash))
                    .orElseThrow(() -> e);
        }
    }

    /** Checked before any transaction starts, so a bad cart never opens one. */
    private static void checkItems(CartSnapshot cart) {
        for (CartItem item : cart.items()) {
            if (item.product() == null || item.product().isBlank() || item.unitPrice() == null
                    || item.unitPrice().signum() < 0 || item.quantity() < 1) {
                throw new CartUnavailableException("Cart service returned an invalid item", null);
            }
        }
    }

    /**
     * The key was used before. The cart is read again to check that this is the same checkout. Two cases still
     * replay without a check: an empty cart, because cart service clears the bought items once the order is
     * confirmed, so a late retry finds nothing; and a cart service that can't be reached, so a retry never fails
     * only because cart service is down. Orders from before the hash was stored have none and replay unchecked.
     */
    private PlaceOrderResult replay(StoredOrder existing, String bearerToken) {
        if (existing.requestHash() == null) {
            return new PlaceOrderResult(existing.order(), true);
        }
        CartSnapshot cart;
        try {
            cart = cartClient.getCart(bearerToken);
        } catch (CartUnavailableException e) {
            log.warn("Cart unavailable while replaying order {}, returned it without the cart check", existing.order().id());
            return new PlaceOrderResult(existing.order(), true);
        }
        if (cart.isEmpty()) {
            return new PlaceOrderResult(existing.order(), true);
        }
        return sameRequestOrRefuse(existing, RequestHash.of(cart));
    }

    private PlaceOrderResult sameRequestOrRefuse(StoredOrder existing, String requestHash) {
        if (existing.requestHash() != null && !existing.requestHash().equals(requestHash)) {
            log.info("Idempotency-Key of order {} reused with a different cart, refused", existing.order().id());
            throw new IdempotencyKeyReusedException();
        }
        return new PlaceOrderResult(existing.order(), true);
    }

    /** Redis first, then Order DB (read-only transaction only on a miss). A customer only ever sees their own orders. */
    public OrderResponse getOrder(String customerId, UUID orderId) {
        Optional<OrderResponse> cached = cache.get(orderId);
        if (cached.isPresent()) {
            if (!cached.get().customerId().equals(customerId)) {
                throw new OrderNotFoundException(orderId);
            }
            return cached.get();
        }
        OrderResponse order = queries.findForCustomer(customerId, orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));
        cache.put(order);
        return order;
    }

    public PageResponse<OrderResponse> listOrders(String customerId, Pageable pageable) {
        return queries.listForCustomer(customerId, pageable);
    }

    /**
     * Status changes through the API. Customers may cancel their own PENDING or CONFIRMED orders.
     * PROCESSING, SHIPPED and DELIVERED need the Keycloak realm role admin. CONFIRMED and REJECTED come only from events.
     *
     * <p>One read-write transaction: the loaded order is changed by dirty checking and its order.status-changed
     * outbox row is written in the same commit. A refused move throws an unchecked exception, so nothing is saved,
     * and the cache entry is only removed after a commit.
     */
    @Transactional
    public OrderResponse changeStatus(String customerId, boolean admin, UUID orderId, OrderStatus target) {
        if (OrderStatus.EVENT_ONLY.contains(target) || target == OrderStatus.PENDING) {
            throw new StatusNotSettableException(target);
        }
        if (target != OrderStatus.CANCELLED && !admin) {
            throw new AccessDeniedException("Only order admins can set " + target);
        }
        Order order = (admin ? orders.findById(orderId) : orders.findByIdAndCustomerId(orderId, customerId))
                .orElseThrow(() -> new OrderNotFoundException(orderId));
        OrderStatus from = order.getStatus();
        order.moveTo(target, clock.instant());
        outbox.add(properties.topics().orderStatusChanged(), OrderEvents.ORDER_STATUS_CHANGED, orderId.toString(),
                new OrderEvents.OrderStatusChanged(orderId, order.getCustomerId(), from, target, null, OrderEvents.lines(order)));
        cache.evictAfterCommit(orderId);
        log.info("Order {} moved from {} to {}", orderId, from, target);
        return OrderResponse.from(order);
    }
}

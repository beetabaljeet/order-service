package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.exception.EmptyCartException;
import com.ecommerce.orderservice.exception.IdempotencyKeyReusedException;
import com.ecommerce.orderservice.exception.OrderNotFoundException;
import com.ecommerce.orderservice.exception.StatusNotSettableException;
import com.ecommerce.orderservice.model.Order;
import com.ecommerce.orderservice.model.OrderResponse;
import com.ecommerce.orderservice.model.OrderStatus;
import com.ecommerce.orderservice.model.PageResponse;
import com.ecommerce.orderservice.model.PlaceOrderResult;
import com.ecommerce.orderservice.repository.OrderRepository;

import com.ecommerce.orderservice.client.CartClient;
import com.ecommerce.orderservice.client.CartItem;
import com.ecommerce.orderservice.client.CartSnapshot;
import com.ecommerce.orderservice.exception.CartUnavailableException;
import com.ecommerce.orderservice.config.AppProperties;
import com.ecommerce.orderservice.messaging.OrderEvents;
import com.ecommerce.orderservice.outbox.OutboxWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository orders;
    private final CartClient cartClient;
    private final OutboxWriter outbox;
    private final OrderCache cache;
    private final AppProperties properties;
    private final TransactionTemplate tx;
    private final Clock clock;

    public OrderService(OrderRepository orders, CartClient cartClient, OutboxWriter outbox, OrderCache cache,
                        AppProperties properties, TransactionTemplate tx, Clock clock) {
        this.orders = orders;
        this.cartClient = cartClient;
        this.outbox = outbox;
        this.cache = cache;
        this.properties = properties;
        this.tx = tx;
        this.clock = clock;
    }

    /**
     * Checkout. A repeated Idempotency-Key returns the order already made for it, as long as it is for the same cart
     * (see {@link RequestHash}); the same key with a different cart is refused with 422. Otherwise the items come from
     * cart service, and the PENDING order and its order.created outbox row are saved in one transaction.
     * The cart is not changed here: cart service clears the bought items when it reads order.confirmed.
     */
    public PlaceOrderResult placeOrder(String customerId, String idempotencyKey, String bearerToken) {
        Optional<StoredOrder> existing = findExisting(customerId, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), bearerToken);
        }

        CartSnapshot cart = cartClient.getCart(bearerToken);
        if (cart.isEmpty()) {
            throw new EmptyCartException();
        }
        String requestHash = RequestHash.of(cart);

        try {
            OrderResponse created = tx.execute(status -> {
                Order order = new Order(UUID.randomUUID(), customerId, idempotencyKey, requestHash,
                        cart.tax() == null ? BigDecimal.ZERO : cart.tax(), clock.instant());
                for (CartItem item : cart.items()) {
                    if (item.product() == null || item.product().isBlank() || item.unitPrice() == null
                            || item.unitPrice().signum() < 0 || item.quantity() < 1) {
                        throw new CartUnavailableException("Cart service returned an invalid item", null);
                    }
                    order.addItem(item.product(), item.title(), item.unitPrice(), item.quantity());
                }
                orders.saveAndFlush(order);
                outbox.add(properties.topics().orderCreated(), OrderEvents.ORDER_CREATED, order.getId().toString(),
                        new OrderEvents.OrderCreated(order.getId(), customerId, OrderEvents.lines(order), order.getTotal()));
                OrderResponse response = OrderResponse.from(order);
                cache.putAfterCommit(response);
                return response;
            });
            log.info("Order {} placed for customer {} with {} items", created.id(), customerId, created.items().size());
            return new PlaceOrderResult(created, false);
        } catch (DataIntegrityViolationException e) {
            // Two requests with the same key raced; the other one won, so return its order if it was for the same cart.
            return findExisting(customerId, idempotencyKey)
                    .map(order -> sameRequestOrRefuse(order, requestHash))
                    .orElseThrow(() -> e);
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

    /** Redis first, then Order DB. A customer only ever sees their own orders. */
    public OrderResponse getOrder(String customerId, UUID orderId) {
        Optional<OrderResponse> cached = cache.get(orderId);
        if (cached.isPresent()) {
            if (!cached.get().customerId().equals(customerId)) {
                throw new OrderNotFoundException(orderId);
            }
            return cached.get();
        }
        OrderResponse order = tx.execute(status -> orders.findByIdAndCustomerId(orderId, customerId)
                .map(OrderResponse::from)
                .orElseThrow(() -> new OrderNotFoundException(orderId)));
        cache.put(order);
        return order;
    }

    @Transactional(readOnly = true)
    public PageResponse<OrderResponse> listOrders(String customerId, Pageable pageable) {
        return PageResponse.from(orders.findByCustomerId(customerId, pageable).map(OrderResponse::from));
    }

    /**
     * Status changes through the API. Customers may cancel their own PENDING or CONFIRMED orders.
     * PROCESSING, SHIPPED and DELIVERED need the Keycloak realm role admin. CONFIRMED and REJECTED come only from events.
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

    private Optional<StoredOrder> findExisting(String customerId, String idempotencyKey) {
        return tx.execute(status -> orders.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey)
                .map(order -> new StoredOrder(OrderResponse.from(order), order.getRequestHash())));
    }

    /** An order found by its Idempotency-Key, with the hash of the cart it was made from. */
    private record StoredOrder(OrderResponse order, String requestHash) {
    }
}

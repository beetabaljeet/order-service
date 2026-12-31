package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.client.CartItem;
import com.ecommerce.orderservice.client.CartSnapshot;
import com.ecommerce.orderservice.config.AppProperties;
import com.ecommerce.orderservice.messaging.OrderEvents;
import com.ecommerce.orderservice.model.Order;
import com.ecommerce.orderservice.model.OrderResponse;
import com.ecommerce.orderservice.outbox.OutboxWriter;
import com.ecommerce.orderservice.repository.OrderRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.UUID;

/**
 * The one write transaction of checkout: the PENDING order, its items and its order.created outbox row are saved
 * together or not at all, so catalog never hears of an order that isn't in the database, and no order exists that
 * catalog will never hear of.
 *
 * <p>It is its own bean on purpose. {@link OrderService#placeOrder} calls it through the Spring proxy, so the
 * {@code @Transactional} here really applies; a call from another method of the same class would skip the proxy and
 * run with no transaction. The cart is read before this runs, so no HTTP call happens while a connection is held.
 *
 * <p>Every failure here is unchecked, so the default rollback rule covers all of them. A duplicate Idempotency-Key
 * shows up as {@code DataIntegrityViolationException} from {@code saveAndFlush}; this transaction is then rolled back
 * and the caller turns it into a replay, outside, in a fresh read.
 */
@Component
public class OrderCreator {

    private final OrderRepository orders;
    private final OutboxWriter outbox;
    private final OrderCache cache;
    private final AppProperties properties;
    private final Clock clock;

    public OrderCreator(OrderRepository orders, OutboxWriter outbox, OrderCache cache, AppProperties properties,
                        Clock clock) {
        this.orders = orders;
        this.outbox = outbox;
        this.cache = cache;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public OrderResponse create(String customerId, String idempotencyKey, String requestHash, CartSnapshot cart) {
        Order order = new Order(UUID.randomUUID(), customerId, idempotencyKey, requestHash,
                cart.tax() == null ? BigDecimal.ZERO : cart.tax(), clock.instant());
        for (CartItem item : cart.items()) {
            order.addItem(item.product(), item.title(), item.unitPrice(), item.quantity());
        }
        // Flush now so a duplicate key fails here, inside this method, and not later at commit.
        orders.saveAndFlush(order);
        outbox.add(properties.topics().orderCreated(), OrderEvents.ORDER_CREATED, order.getId().toString(),
                new OrderEvents.OrderCreated(order.getId(), customerId, OrderEvents.lines(order), order.getTotal()));
        OrderResponse response = OrderResponse.from(order);
        cache.putAfterCommit(response);
        return response;
    }
}

package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.model.Order;
import com.ecommerce.orderservice.model.OrderStatus;
import com.ecommerce.orderservice.repository.OrderRepository;

import com.ecommerce.orderservice.config.AppProperties;
import com.ecommerce.orderservice.messaging.OrderEvents;
import com.ecommerce.orderservice.messaging.ProcessedEvent;
import com.ecommerce.orderservice.messaging.ProcessedEventRepository;
import com.ecommerce.orderservice.outbox.OutboxWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.UUID;

/**
 * Applies catalog's reservation results. Each event is handled once: its id is saved in processed_events in the
 * same transaction as the order change, so a redelivered event is skipped.
 *
 * <p>Each handler is one read-write transaction (REQUIRED). The processed_events row, the status change (saved by
 * dirty checking at commit, no explicit save) and the outbox row commit together or not at all. If anything fails,
 * all three roll back and Kafka redelivers, so the event is applied once.
 *
 * <p>An event that no longer applies (unknown order, order not PENDING, for example item.rejected for an order the
 * customer already cancelled) returns normally instead of throwing. The transaction then commits with only the
 * processed_events row, so the event counts as handled and is not retried. That is why no {@code noRollbackFor}
 * is needed here: nothing is thrown for those cases. The Kafka listener itself has no transaction; it only parses.
 */
@Component
public class ReservationResultService {

    private static final Logger log = LoggerFactory.getLogger(ReservationResultService.class);

    private final OrderRepository orders;
    private final ProcessedEventRepository processed;
    private final OutboxWriter outbox;
    private final OrderCache cache;
    private final AppProperties properties;
    private final Clock clock;

    public ReservationResultService(OrderRepository orders, ProcessedEventRepository processed, OutboxWriter outbox,
                             OrderCache cache, AppProperties properties, Clock clock) {
        this.orders = orders;
        this.processed = processed;
        this.outbox = outbox;
        this.cache = cache;
        this.properties = properties;
        this.clock = clock;
    }

    /** PENDING becomes CONFIRMED and order.confirmed tells cart service to clear the bought items. */
    @Transactional
    public void onItemReserved(String eventId, UUID orderId, String topic) {
        if (!firstTime(eventId, topic)) {
            return;
        }
        Order order = orders.findById(orderId).orElse(null);
        if (order == null) {
            log.warn("item.reserved {} for unknown order {}, ignored", eventId, orderId);
            return;
        }
        switch (order.getStatus()) {
            case PENDING -> {
                order.moveTo(OrderStatus.CONFIRMED, clock.instant());
                outbox.add(properties.topics().orderConfirmed(), OrderEvents.ORDER_CONFIRMED, orderId.toString(),
                        new OrderEvents.OrderConfirmed(orderId, order.getCustomerId(), OrderEvents.lines(order)));
                cache.evictAfterCommit(orderId);
                log.info("Order {} confirmed", orderId);
            }
            case CANCELLED -> {
                // Cancelled while catalog was reserving: say CANCELLED again so catalog releases the stock it just held.
                outbox.add(properties.topics().orderStatusChanged(), OrderEvents.ORDER_STATUS_CHANGED, orderId.toString(),
                        new OrderEvents.OrderStatusChanged(orderId, order.getCustomerId(), OrderStatus.CANCELLED,
                                OrderStatus.CANCELLED, "Reserved after cancellation", OrderEvents.lines(order)));
                log.info("Order {} was reserved after it was cancelled, asked catalog to release", orderId);
            }
            default -> log.info("item.reserved {} ignored: order {} is already {}", eventId, orderId, order.getStatus());
        }
    }

    /** PENDING becomes REJECTED, for example when an item is out of stock. */
    @Transactional
    public void onItemRejected(String eventId, UUID orderId, String reason, String topic) {
        if (!firstTime(eventId, topic)) {
            return;
        }
        Order order = orders.findById(orderId).orElse(null);
        if (order == null) {
            log.warn("item.rejected {} for unknown order {}, ignored", eventId, orderId);
            return;
        }
        if (order.getStatus() != OrderStatus.PENDING) {
            log.info("item.rejected {} ignored: order {} is already {}", eventId, orderId, order.getStatus());
            return;
        }
        order.reject(reason, clock.instant());
        outbox.add(properties.topics().orderStatusChanged(), OrderEvents.ORDER_STATUS_CHANGED, orderId.toString(),
                new OrderEvents.OrderStatusChanged(orderId, order.getCustomerId(), OrderStatus.PENDING,
                        OrderStatus.REJECTED, reason, OrderEvents.lines(order)));
        cache.evictAfterCommit(orderId);
        log.info("Order {} rejected: {}", orderId, reason);
    }

    private boolean firstTime(String eventId, String topic) {
        if (processed.existsById(eventId)) {
            log.info("Event {} from {} already handled, skipped", eventId, topic);
            return false;
        }
        processed.save(new ProcessedEvent(eventId, topic, clock.instant()));
        return true;
    }
}

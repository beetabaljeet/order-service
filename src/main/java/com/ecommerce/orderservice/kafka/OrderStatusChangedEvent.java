package com.ecommerce.orderservice.kafka;

import com.ecommerce.orderservice.model.Order;
import com.ecommerce.orderservice.model.OrderStatus;
import java.time.Instant;
import java.util.UUID;

public record OrderStatusChangedEvent(
        UUID orderId,
        String customerId,
        OrderStatus previousStatus,
        OrderStatus newStatus,
        Instant occurredAt) {

    public static OrderStatusChangedEvent from(Order order, OrderStatus previousStatus) {
        return new OrderStatusChangedEvent(
                order.getId(),
                order.getCustomerId(),
                previousStatus,
                order.getStatus(),
                order.getUpdatedAt());
    }
}

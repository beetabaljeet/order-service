package com.ecommerce.orderservice.messaging;

import com.ecommerce.orderservice.model.Order;
import com.ecommerce.orderservice.model.OrderStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Payloads of the events order service publishes. See docs/event-contracts.md. */
public final class OrderEvents {

    public static final String ORDER_CREATED = "OrderCreated";
    public static final String ORDER_CONFIRMED = "OrderConfirmed";
    public static final String ORDER_STATUS_CHANGED = "OrderStatusChanged";

    private OrderEvents() {
    }

    public record Line(String catalogItemId, int quantity, BigDecimal unitPrice) {
    }

    /** order.created: catalog reserves stock for every line, then answers item.reserved or item.rejected. */
    public record OrderCreated(UUID orderId, String customerId, List<Line> items, BigDecimal total) {
    }

    /** order.confirmed: cart service removes these items from the customer's cart. */
    public record OrderConfirmed(UUID orderId, String customerId, List<Line> items) {
    }

    /** order.status-changed: every other change. On CANCELLED, catalog releases the reserved stock. */
    public record OrderStatusChanged(UUID orderId, String customerId, OrderStatus from, OrderStatus to,
                                     String reason, List<Line> items) {
    }

    public static List<Line> lines(Order order) {
        return order.getItems().stream()
                .map(i -> new Line(i.getCatalogItemId(), i.getQuantity(), i.getUnitPrice()))
                .toList();
    }
}

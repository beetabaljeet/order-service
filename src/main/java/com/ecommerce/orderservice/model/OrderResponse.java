package com.ecommerce.orderservice.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** API view of an order. Also what is cached in Redis under order:{id}. */
public record OrderResponse(UUID id,
                            String customerId,
                            OrderStatus status,
                            List<Item> items,
                            BigDecimal subtotal,
                            BigDecimal tax,
                            BigDecimal total,
                            String rejectReason,
                            Instant createdAt,
                            Instant updatedAt) {

    public record Item(String catalogItemId, String title, BigDecimal unitPrice, int quantity, BigDecimal lineTotal) {
    }

    public static OrderResponse from(Order order) {
        List<Item> items = order.getItems().stream()
                .map(i -> new Item(i.getCatalogItemId(), i.getTitle(), i.getUnitPrice(), i.getQuantity(), i.getLineTotal()))
                .toList();
        return new OrderResponse(order.getId(), order.getCustomerId(), order.getStatus(), items,
                order.getSubtotal(), order.getTax(), order.getTotal(), order.getRejectReason(),
                order.getCreatedAt(), order.getUpdatedAt());
    }
}

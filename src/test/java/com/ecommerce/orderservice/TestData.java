package com.ecommerce.orderservice;

import com.ecommerce.orderservice.client.CartItem;
import com.ecommerce.orderservice.client.CartSnapshot;
import com.ecommerce.orderservice.config.AppProperties;
import com.ecommerce.orderservice.model.Order;
import com.ecommerce.orderservice.service.RequestHash;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class TestData {

    public static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");

    private TestData() {
    }

    public static AppProperties properties() {
        return new AppProperties(
                new AppProperties.Cart("http://cart-service", Duration.ofSeconds(2), Duration.ofSeconds(3)),
                new AppProperties.Outbox(500, 100, Duration.ofDays(7)),
                new AppProperties.ProcessedEvents(Duration.ofDays(14)),
                new AppProperties.Cache(Duration.ofMinutes(10)),
                new AppProperties.Topics("order.created", "order.confirmed", "order.status-changed",
                        "item.reserved", "item.rejected", 1, 1));
    }

    public static CartSnapshot cart() {
        return new CartSnapshot(List.of(
                new CartItem("cornflakes", "Corn Flakes", new BigDecimal("2.52"), 2),
                new CartItem("weetabix", "Weetabix", new BigDecimal("9.98"), 1)),
                new BigDecimal("15.02"), new BigDecimal("1.88"), new BigDecimal("16.90"));
    }

    /** An order made from {@link #cart()}, with the cart's request hash stored. */
    public static Order order(String customerId) {
        Order order = new Order(UUID.randomUUID(), customerId, "key-" + UUID.randomUUID(), RequestHash.of(cart()),
                new BigDecimal("1.88"), NOW);
        order.addItem("cornflakes", "Corn Flakes", new BigDecimal("2.52"), 2);
        order.addItem("weetabix", "Weetabix", new BigDecimal("9.98"), 1);
        return order;
    }
}

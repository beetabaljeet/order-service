package com.ecommerce.orderservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/** Settings under the "app" prefix in application.yml. */
@ConfigurationProperties(prefix = "app")
public record AppProperties(Cart cart, Outbox outbox, ProcessedEvents processedEvents, Cache cache, Topics topics) {

    /** Where cart service lives (in EKS: http://cart-service) and how long to wait for it at checkout. */
    public record Cart(@DefaultValue("http://cart-service") String baseUrl,
                       @DefaultValue("2s") Duration connectTimeout,
                       @DefaultValue("3s") Duration readTimeout) {
    }

    public record Outbox(@DefaultValue("500") long pollIntervalMs,
                         @DefaultValue("100") int batchSize,
                         @DefaultValue("7d") Duration retention) {
    }

    /** How long ids of handled Kafka events are kept for deduplication before ProcessedEventCleanup deletes them. */
    public record ProcessedEvents(@DefaultValue("14d") Duration retention) {
    }

    /** Redis cache for GET /orders/{id}. */
    public record Cache(@DefaultValue("10m") Duration ttl) {
    }

    public record Topics(@DefaultValue("order.created") String orderCreated,
                         @DefaultValue("order.confirmed") String orderConfirmed,
                         @DefaultValue("order.status-changed") String orderStatusChanged,
                         @DefaultValue("item.reserved") String itemReserved,
                         @DefaultValue("item.rejected") String itemRejected,
                         @DefaultValue("3") int partitions,
                         @DefaultValue("1") int replicas) {
    }
}

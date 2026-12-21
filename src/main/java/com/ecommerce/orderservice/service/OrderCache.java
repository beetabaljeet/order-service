package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.model.OrderResponse;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ecommerce.orderservice.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Optional;
import java.util.UUID;

/**
 * Redis read cache for GET /orders/{id}, key order:{id}. Redis is only a cache: if it is down, reads fall back to
 * Order DB and the order flow carries on. Entries are written or removed only after the database commit.
 */
@Component
public class OrderCache {

    private static final Logger log = LoggerFactory.getLogger(OrderCache.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final AppProperties properties;

    public OrderCache(StringRedisTemplate redis, ObjectMapper objectMapper, AppProperties properties) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    static String key(UUID orderId) {
        return "order:" + orderId;
    }

    public Optional<OrderResponse> get(UUID orderId) {
        try {
            String json = redis.opsForValue().get(key(orderId));
            return json == null ? Optional.empty() : Optional.of(objectMapper.readValue(json, OrderResponse.class));
        } catch (JsonProcessingException e) {
            log.warn("Ignoring unreadable cache entry for order {}", orderId);
            evictNow(orderId);
            return Optional.empty();
        } catch (RuntimeException e) {
            log.warn("Redis unavailable, reading order {} from the database: {}", orderId, e.getMessage());
            return Optional.empty();
        }
    }

    public void put(OrderResponse order) {
        try {
            redis.opsForValue().set(key(order.id()), objectMapper.writeValueAsString(order), properties.cache().ttl());
        } catch (JsonProcessingException | RuntimeException e) {
            log.warn("Could not cache order {}: {}", order.id(), e.getMessage());
        }
    }

    public void evictNow(UUID orderId) {
        try {
            redis.delete(key(orderId));
        } catch (RuntimeException e) {
            log.warn("Could not remove order {} from the cache: {}", orderId, e.getMessage());
        }
    }

    /** Removes the entry once the current transaction commits, so a reader can't re-cache the old state. */
    public void evictAfterCommit(UUID orderId) {
        afterCommit(() -> evictNow(orderId));
    }

    public void putAfterCommit(OrderResponse order) {
        afterCommit(() -> put(order));
    }

    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }
}

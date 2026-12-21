package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.model.OrderResponse;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.ecommerce.orderservice.TestData;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OrderCacheTest {

    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private final OrderCache cache = new OrderCache(redis, objectMapper, TestData.properties());

    @Test
    void readsACachedOrder() throws Exception {
        OrderResponse order = OrderResponse.from(TestData.order("cust-1"));
        when(redis.opsForValue()).thenReturn(values);
        when(values.get("order:" + order.id())).thenReturn(objectMapper.writeValueAsString(order));

        assertThat(cache.get(order.id())).contains(order);
    }

    @Test
    void redisDownMeansACacheMiss() {
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(org.mockito.ArgumentMatchers.anyString()))
                .thenThrow(new RedisConnectionFailureException("down"));

        assertThat(cache.get(UUID.randomUUID())).isEmpty();
    }
}

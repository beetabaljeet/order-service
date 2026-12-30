package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.TestData;
import com.ecommerce.orderservice.client.CartItem;
import com.ecommerce.orderservice.client.CartSnapshot;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RequestHashTest {

    @Test
    void isA64CharacterHexSha256() {
        assertThat(RequestHash.of(TestData.cart())).hasSize(64).matches("[0-9a-f]{64}");
    }

    @Test
    void lineOrderAndPricesDoNotChangeTheHash() {
        CartSnapshot reordered = new CartSnapshot(List.of(
                new CartItem("weetabix", "Weetabix", new BigDecimal("10.49"), 1),
                new CartItem("cornflakes", "Corn Flakes", new BigDecimal("2.99"), 2)),
                null, null, null);

        assertThat(RequestHash.of(reordered)).isEqualTo(RequestHash.of(TestData.cart()));
    }

    @Test
    void aDifferentQuantityOrProductChangesTheHash() {
        CartSnapshot moreCornflakes = new CartSnapshot(List.of(
                new CartItem("cornflakes", "Corn Flakes", new BigDecimal("2.52"), 3),
                new CartItem("weetabix", "Weetabix", new BigDecimal("9.98"), 1)), null, null, null);
        CartSnapshot otherProduct = new CartSnapshot(List.of(
                new CartItem("cornflakes", "Corn Flakes", new BigDecimal("2.52"), 2),
                new CartItem("shreddies", "Shreddies", new BigDecimal("9.98"), 1)), null, null, null);

        assertThat(RequestHash.of(moreCornflakes)).isNotEqualTo(RequestHash.of(TestData.cart()));
        assertThat(RequestHash.of(otherProduct)).isNotEqualTo(RequestHash.of(TestData.cart()));
    }
}

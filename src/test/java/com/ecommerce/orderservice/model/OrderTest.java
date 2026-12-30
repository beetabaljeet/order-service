package com.ecommerce.orderservice.model;

import com.ecommerce.orderservice.exception.InvalidOrderStatusTransitionException;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderTest {

    private static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");

    @Test
    void totalsAreTheSumOfTheLinesPlusTax() {
        Order order = new Order(UUID.randomUUID(), "cust-1", "key-1", null, new BigDecimal("1.88"), NOW);
        order.addItem("cornflakes", "Corn Flakes", new BigDecimal("2.52"), 2);
        order.addItem("weetabix", "Weetabix", new BigDecimal("9.98"), 1);

        assertThat(order.getSubtotal()).isEqualByComparingTo("15.02");
        assertThat(order.getTax()).isEqualByComparingTo("1.88");
        assertThat(order.getTotal()).isEqualByComparingTo("16.90");
        assertThat(order.getItems()).extracting(OrderItem::getLineTotal)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("5.04"), new BigDecimal("9.98"));
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
    }

    @Test
    void rejectKeepsTheReason() {
        Order order = new Order(UUID.randomUUID(), "cust-1", "key-1", null, BigDecimal.ZERO, NOW);
        order.reject("Out of stock", NOW.plusSeconds(1));

        assertThat(order.getStatus()).isEqualTo(OrderStatus.REJECTED);
        assertThat(order.getRejectReason()).isEqualTo("Out of stock");
        assertThat(order.getUpdatedAt()).isEqualTo(NOW.plusSeconds(1));
    }

    @Test
    void invalidMoveIsRefused() {
        Order order = new Order(UUID.randomUUID(), "cust-1", "key-1", null, BigDecimal.ZERO, NOW);

        assertThatThrownBy(() -> order.moveTo(OrderStatus.SHIPPED, NOW))
                .isInstanceOf(InvalidOrderStatusTransitionException.class)
                .hasMessageContaining("PENDING to SHIPPED");
    }
}

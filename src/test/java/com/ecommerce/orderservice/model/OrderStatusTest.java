package com.ecommerce.orderservice.model;

import org.junit.jupiter.api.Test;

import static com.ecommerce.orderservice.model.OrderStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

class OrderStatusTest {

    @Test
    void pendingCanBeConfirmedRejectedOrCancelled() {
        assertThat(PENDING.canMoveTo(CONFIRMED)).isTrue();
        assertThat(PENDING.canMoveTo(REJECTED)).isTrue();
        assertThat(PENDING.canMoveTo(CANCELLED)).isTrue();
        assertThat(PENDING.canMoveTo(SHIPPED)).isFalse();
    }

    @Test
    void confirmedOrderFollowsTheDeliveryPath() {
        assertThat(CONFIRMED.canMoveTo(PROCESSING)).isTrue();
        assertThat(CONFIRMED.canMoveTo(CANCELLED)).isTrue();
        assertThat(PROCESSING.canMoveTo(SHIPPED)).isTrue();
        assertThat(SHIPPED.canMoveTo(DELIVERED)).isTrue();
        assertThat(PROCESSING.canMoveTo(CANCELLED)).isFalse();
    }

    @Test
    void finalStatusesNeverChange() {
        for (OrderStatus next : values()) {
            assertThat(REJECTED.canMoveTo(next)).isFalse();
            assertThat(DELIVERED.canMoveTo(next)).isFalse();
            assertThat(CANCELLED.canMoveTo(next)).isFalse();
        }
    }
}

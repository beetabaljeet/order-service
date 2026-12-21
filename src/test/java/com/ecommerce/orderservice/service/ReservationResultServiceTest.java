package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.model.Order;
import com.ecommerce.orderservice.model.OrderStatus;
import com.ecommerce.orderservice.repository.OrderRepository;

import com.ecommerce.orderservice.TestData;
import com.ecommerce.orderservice.messaging.OrderEvents;
import com.ecommerce.orderservice.messaging.ProcessedEventRepository;
import com.ecommerce.orderservice.outbox.OutboxWriter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ReservationResultServiceTest {

    private final OrderRepository orders = mock(OrderRepository.class);
    private final ProcessedEventRepository processed = mock(ProcessedEventRepository.class);
    private final OutboxWriter outbox = mock(OutboxWriter.class);
    private final OrderCache cache = mock(OrderCache.class);
    private ReservationResultService handler;

    @BeforeEach
    void setUp() {
        handler = new ReservationResultService(orders, processed, outbox, cache, TestData.properties(),
                Clock.fixed(TestData.NOW, ZoneOffset.UTC));
    }

    @Test
    void reservedConfirmsThePendingOrderAndTellsCartToClearItems() {
        Order order = TestData.order("cust-1");
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));

        handler.onItemReserved("evt-1", order.getId(), "item.reserved");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(outbox).add(eq("order.confirmed"), eq(OrderEvents.ORDER_CONFIRMED), eq(order.getId().toString()), payload.capture());
        OrderEvents.OrderConfirmed event = (OrderEvents.OrderConfirmed) payload.getValue();
        assertThat(event.customerId()).isEqualTo("cust-1");
        assertThat(event.items()).extracting(OrderEvents.Line::catalogItemId).containsExactly("cornflakes", "weetabix");
        verify(processed).save(any());
        verify(cache).evictAfterCommit(order.getId());
    }

    @Test
    void redeliveredEventChangesNothing() {
        when(processed.existsById("evt-1")).thenReturn(true);

        handler.onItemReserved("evt-1", UUID.randomUUID(), "item.reserved");

        verifyNoInteractions(orders, outbox);
        verify(processed, never()).save(any());
    }

    @Test
    void reservedAfterCancelAsksCatalogToReleaseAgain() {
        Order order = TestData.order("cust-1");
        order.moveTo(OrderStatus.CANCELLED, TestData.NOW);
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));

        handler.onItemReserved("evt-2", order.getId(), "item.reserved");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(outbox).add(eq("order.status-changed"), anyString(), anyString(), payload.capture());
        assertThat(((OrderEvents.OrderStatusChanged) payload.getValue()).to()).isEqualTo(OrderStatus.CANCELLED);
    }

    @Test
    void rejectedRejectsThePendingOrder() {
        Order order = TestData.order("cust-1");
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));

        handler.onItemRejected("evt-3", order.getId(), "weetabix out of stock", "item.rejected");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.REJECTED);
        assertThat(order.getRejectReason()).isEqualTo("weetabix out of stock");
        verify(outbox).add(eq("order.status-changed"), eq(OrderEvents.ORDER_STATUS_CHANGED), anyString(), any());
    }

    @Test
    void rejectedForAConfirmedOrderIsIgnored() {
        Order order = TestData.order("cust-1");
        order.moveTo(OrderStatus.CONFIRMED, TestData.NOW);
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));

        handler.onItemRejected("evt-4", order.getId(), "late", "item.rejected");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        verifyNoInteractions(outbox);
    }

    @Test
    void unknownOrderIsIgnored() {
        when(orders.findById(any())).thenReturn(Optional.empty());

        handler.onItemReserved("evt-5", UUID.randomUUID(), "item.reserved");

        verifyNoInteractions(outbox);
    }
}

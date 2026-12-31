package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.exception.EmptyCartException;
import com.ecommerce.orderservice.exception.IdempotencyKeyReusedException;
import com.ecommerce.orderservice.exception.InvalidOrderStatusTransitionException;
import com.ecommerce.orderservice.exception.OrderNotFoundException;
import com.ecommerce.orderservice.exception.StatusNotSettableException;
import com.ecommerce.orderservice.model.Order;
import com.ecommerce.orderservice.model.OrderResponse;
import com.ecommerce.orderservice.model.OrderStatus;
import com.ecommerce.orderservice.model.PlaceOrderResult;
import com.ecommerce.orderservice.repository.OrderRepository;

import com.ecommerce.orderservice.TestData;
import com.ecommerce.orderservice.client.CartClient;
import com.ecommerce.orderservice.client.CartItem;
import com.ecommerce.orderservice.client.CartSnapshot;
import com.ecommerce.orderservice.exception.CartUnavailableException;
import com.ecommerce.orderservice.messaging.OrderEvents;
import com.ecommerce.orderservice.outbox.OutboxWriter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OrderServiceTest {

    private final OrderRepository orders = mock(OrderRepository.class);
    private final CartClient cartClient = mock(CartClient.class);
    private final OutboxWriter outbox = mock(OutboxWriter.class);
    private final OrderCache cache = mock(OrderCache.class);
    private OrderService service;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(TestData.NOW, ZoneOffset.UTC);
        service = new OrderService(orders, new OrderQueryService(orders),
                new OrderCreator(orders, outbox, cache, TestData.properties(), clock),
                cartClient, outbox, cache, TestData.properties(), clock);
        when(orders.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void placeOrderSavesPendingOrderFromTheCartAndWritesOrderCreated() {
        when(orders.findByCustomerIdAndIdempotencyKey("cust-1", "key-1")).thenReturn(Optional.empty());
        when(cartClient.getCart("token")).thenReturn(TestData.cart());

        PlaceOrderResult result = service.placeOrder("cust-1", "key-1", "token");

        assertThat(result.replayed()).isFalse();
        OrderResponse order = result.order();
        assertThat(order.status()).isEqualTo(OrderStatus.PENDING);
        assertThat(order.customerId()).isEqualTo("cust-1");
        assertThat(order.items()).extracting(OrderResponse.Item::catalogItemId).containsExactly("cornflakes", "weetabix");
        assertThat(order.total()).isEqualByComparingTo("16.90");

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(outbox).add(eq("order.created"), eq(OrderEvents.ORDER_CREATED), eq(order.id().toString()), payload.capture());
        OrderEvents.OrderCreated event = (OrderEvents.OrderCreated) payload.getValue();
        assertThat(event.items()).hasSize(2);
        assertThat(event.total()).isEqualByComparingTo("16.90");
        verify(cache).putAfterCommit(order);
    }

    @Test
    void placedOrderStoresTheRequestHashOfTheCart() {
        when(orders.findByCustomerIdAndIdempotencyKey("cust-1", "key-1")).thenReturn(Optional.empty());
        when(cartClient.getCart("token")).thenReturn(TestData.cart());

        service.placeOrder("cust-1", "key-1", "token");

        ArgumentCaptor<Order> saved = ArgumentCaptor.forClass(Order.class);
        verify(orders).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getRequestHash()).isEqualTo(RequestHash.of(TestData.cart())).hasSize(64);
    }

    @Test
    void repeatedIdempotencyKeyWithTheSameCartReturnsTheSameOrder() {
        Order existing = TestData.order("cust-1");
        when(orders.findByCustomerIdAndIdempotencyKey("cust-1", "key-1")).thenReturn(Optional.of(existing));
        when(cartClient.getCart("token")).thenReturn(TestData.cart());

        PlaceOrderResult result = service.placeOrder("cust-1", "key-1", "token");

        assertThat(result.replayed()).isTrue();
        assertThat(result.order().id()).isEqualTo(existing.getId());
        verify(orders, never()).saveAndFlush(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void repeatedIdempotencyKeyWithADifferentCartIsRefused() {
        Order existing = TestData.order("cust-1");
        when(orders.findByCustomerIdAndIdempotencyKey("cust-1", "key-1")).thenReturn(Optional.of(existing));
        when(cartClient.getCart("token")).thenReturn(new CartSnapshot(
                List.of(new CartItem("cornflakes", "Corn Flakes", new BigDecimal("2.52"), 5)),
                new BigDecimal("12.60"), BigDecimal.ZERO, new BigDecimal("12.60")));

        assertThatThrownBy(() -> service.placeOrder("cust-1", "key-1", "token"))
                .isInstanceOf(IdempotencyKeyReusedException.class);
        verify(orders, never()).saveAndFlush(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void repeatedIdempotencyKeyAfterTheCartWasClearedReturnsTheSameOrder() {
        Order existing = TestData.order("cust-1");
        when(orders.findByCustomerIdAndIdempotencyKey("cust-1", "key-1")).thenReturn(Optional.of(existing));
        when(cartClient.getCart("token")).thenReturn(new CartSnapshot(List.of(), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO));

        PlaceOrderResult result = service.placeOrder("cust-1", "key-1", "token");

        assertThat(result.replayed()).isTrue();
        assertThat(result.order().id()).isEqualTo(existing.getId());
    }

    @Test
    void repeatedIdempotencyKeyStillReplaysWhenCartServiceIsDown() {
        Order existing = TestData.order("cust-1");
        when(orders.findByCustomerIdAndIdempotencyKey("cust-1", "key-1")).thenReturn(Optional.of(existing));
        when(cartClient.getCart("token")).thenThrow(new CartUnavailableException("down", null));

        PlaceOrderResult result = service.placeOrder("cust-1", "key-1", "token");

        assertThat(result.replayed()).isTrue();
        assertThat(result.order().id()).isEqualTo(existing.getId());
    }

    @Test
    void orderFromBeforeTheHashWasStoredReplaysWithoutReadingTheCart() {
        Order legacy = new Order(UUID.randomUUID(), "cust-1", "key-1", null, BigDecimal.ZERO, TestData.NOW);
        legacy.addItem("cornflakes", "Corn Flakes", new BigDecimal("2.52"), 1);
        when(orders.findByCustomerIdAndIdempotencyKey("cust-1", "key-1")).thenReturn(Optional.of(legacy));

        PlaceOrderResult result = service.placeOrder("cust-1", "key-1", "token");

        assertThat(result.replayed()).isTrue();
        verifyNoInteractions(cartClient, outbox);
    }

    @Test
    void racingRequestWithTheSameKeyButADifferentCartIsRefused() {
        Order winner = TestData.order("cust-1");
        when(orders.findByCustomerIdAndIdempotencyKey("cust-1", "key-1"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(winner));
        when(cartClient.getCart("token")).thenReturn(new CartSnapshot(
                List.of(new CartItem("weetabix", "Weetabix", new BigDecimal("9.98"), 3)),
                new BigDecimal("29.94"), BigDecimal.ZERO, new BigDecimal("29.94")));
        when(orders.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("duplicate key"));

        assertThatThrownBy(() -> service.placeOrder("cust-1", "key-1", "token"))
                .isInstanceOf(IdempotencyKeyReusedException.class);
    }

    @Test
    void racingRequestWithTheSameKeyReturnsTheWinnersOrder() {
        Order winner = TestData.order("cust-1");
        when(orders.findByCustomerIdAndIdempotencyKey("cust-1", "key-1"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(winner));
        when(cartClient.getCart("token")).thenReturn(TestData.cart());
        when(orders.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("duplicate key"));

        PlaceOrderResult result = service.placeOrder("cust-1", "key-1", "token");

        assertThat(result.replayed()).isTrue();
        assertThat(result.order().id()).isEqualTo(winner.getId());
    }

    @Test
    void emptyCartIsRefused() {
        when(orders.findByCustomerIdAndIdempotencyKey(anyString(), anyString())).thenReturn(Optional.empty());
        when(cartClient.getCart("token")).thenReturn(new CartSnapshot(List.of(), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO));

        assertThatThrownBy(() -> service.placeOrder("cust-1", "key-1", "token")).isInstanceOf(EmptyCartException.class);
        verify(orders, never()).saveAndFlush(any());
    }

    @Test
    void cartItemWithoutPriceIsRefused() {
        when(orders.findByCustomerIdAndIdempotencyKey(anyString(), anyString())).thenReturn(Optional.empty());
        when(cartClient.getCart("token")).thenReturn(new CartSnapshot(
                List.of(new CartItem("cornflakes", "Corn Flakes", null, 1)), null, null, null));

        assertThatThrownBy(() -> service.placeOrder("cust-1", "key-1", "token")).isInstanceOf(CartUnavailableException.class);
        verify(orders, never()).saveAndFlush(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void getOrderUsesTheCacheFirst() {
        OrderResponse cached = OrderResponse.from(TestData.order("cust-1"));
        when(cache.get(cached.id())).thenReturn(Optional.of(cached));

        assertThat(service.getOrder("cust-1", cached.id())).isEqualTo(cached);
        verify(orders, never()).findByIdAndCustomerId(any(), any());
    }

    @Test
    void getOrderFallsBackToTheDatabaseAndCachesTheResult() {
        Order order = TestData.order("cust-1");
        when(cache.get(order.getId())).thenReturn(Optional.empty());
        when(orders.findByIdAndCustomerId(order.getId(), "cust-1")).thenReturn(Optional.of(order));

        OrderResponse response = service.getOrder("cust-1", order.getId());

        assertThat(response.id()).isEqualTo(order.getId());
        verify(cache).put(response);
    }

    @Test
    void anotherCustomersOrderIsNotFound() {
        OrderResponse cached = OrderResponse.from(TestData.order("cust-2"));
        when(cache.get(cached.id())).thenReturn(Optional.of(cached));

        assertThatThrownBy(() -> service.getOrder("cust-1", cached.id())).isInstanceOf(OrderNotFoundException.class);
    }

    @Test
    void customerCanCancelTheirOrderAndCatalogIsTold() {
        Order order = TestData.order("cust-1");
        when(orders.findByIdAndCustomerId(order.getId(), "cust-1")).thenReturn(Optional.of(order));

        OrderResponse response = service.changeStatus("cust-1", false, order.getId(), OrderStatus.CANCELLED);

        assertThat(response.status()).isEqualTo(OrderStatus.CANCELLED);
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(outbox).add(eq("order.status-changed"), eq(OrderEvents.ORDER_STATUS_CHANGED), eq(order.getId().toString()), payload.capture());
        OrderEvents.OrderStatusChanged event = (OrderEvents.OrderStatusChanged) payload.getValue();
        assertThat(event.from()).isEqualTo(OrderStatus.PENDING);
        assertThat(event.to()).isEqualTo(OrderStatus.CANCELLED);
        verify(cache).evictAfterCommit(order.getId());
    }

    @Test
    void customerCannotShipAnOrder() {
        assertThatThrownBy(() -> service.changeStatus("cust-1", false, UUID.randomUUID(), OrderStatus.PROCESSING))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void adminCanMoveAConfirmedOrderOn() {
        Order order = TestData.order("cust-1");
        order.moveTo(OrderStatus.CONFIRMED, TestData.NOW);
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));

        assertThat(service.changeStatus("admin-1", true, order.getId(), OrderStatus.PROCESSING).status())
                .isEqualTo(OrderStatus.PROCESSING);
    }

    @Test
    void confirmedCanOnlyComeFromEvents() {
        assertThatThrownBy(() -> service.changeStatus("admin-1", true, UUID.randomUUID(), OrderStatus.CONFIRMED))
                .isInstanceOf(StatusNotSettableException.class);
    }

    @Test
    void invalidMoveIsAConflict() {
        Order order = TestData.order("cust-1");
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> service.changeStatus("admin-1", true, order.getId(), OrderStatus.SHIPPED))
                .isInstanceOf(InvalidOrderStatusTransitionException.class);
        verifyNoInteractions(outbox);
    }
}

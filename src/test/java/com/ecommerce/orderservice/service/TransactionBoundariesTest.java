package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.RecordingTransactionManager;
import com.ecommerce.orderservice.TestData;
import com.ecommerce.orderservice.client.CartClient;
import com.ecommerce.orderservice.client.CartItem;
import com.ecommerce.orderservice.client.CartSnapshot;
import com.ecommerce.orderservice.config.AppProperties;
import com.ecommerce.orderservice.exception.CartUnavailableException;
import com.ecommerce.orderservice.exception.InvalidOrderStatusTransitionException;
import com.ecommerce.orderservice.messaging.ProcessedEventRepository;
import com.ecommerce.orderservice.model.Order;
import com.ecommerce.orderservice.model.OrderResponse;
import com.ecommerce.orderservice.model.OrderStatus;
import com.ecommerce.orderservice.model.PlaceOrderResult;
import com.ecommerce.orderservice.outbox.OutboxRepository;
import com.ecommerce.orderservice.outbox.OutboxWriter;
import com.ecommerce.orderservice.repository.OrderRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Checks the transaction boundaries of each order use case through the real Spring proxies, with a transaction
 * manager that records begin, commit and rollback. No database or Docker needed; the repositories are mocks.
 * What the database does with a commit or a rollback is covered by OrderFlowIT (Testcontainers).
 */
@SpringJUnitConfig(TransactionBoundariesTest.Config.class)
class TransactionBoundariesTest {

    private static final String RO = "begin read-only";
    private static final String RW = "begin read-write";

    @Configuration
    @EnableTransactionManagement
    @Import({OrderService.class, OrderQueryService.class, OrderCreator.class, ReservationResultService.class,
            OutboxWriter.class})
    static class Config {

        @Bean
        RecordingTransactionManager transactionManager() {
            return new RecordingTransactionManager();
        }

        @Bean
        OrderRepository orderRepository() {
            return mock(OrderRepository.class);
        }

        @Bean
        OutboxRepository outboxRepository() {
            return mock(OutboxRepository.class);
        }

        @Bean
        ProcessedEventRepository processedEventRepository() {
            return mock(ProcessedEventRepository.class);
        }

        @Bean
        CartClient cartClient() {
            return mock(CartClient.class);
        }

        @Bean
        OrderCache orderCache() {
            return mock(OrderCache.class);
        }

        @Bean
        AppProperties appProperties() {
            return TestData.properties();
        }

        @Bean
        Clock clock() {
            return Clock.fixed(TestData.NOW, ZoneOffset.UTC);
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper().registerModule(new JavaTimeModule());
        }
    }

    @Autowired
    private RecordingTransactionManager txManager;
    @Autowired
    private OrderService orderService;
    @Autowired
    private ReservationResultService reservations;
    @Autowired
    private OutboxWriter outboxWriter;
    @Autowired
    private OrderRepository orders;
    @Autowired
    private OutboxRepository outboxRepository;
    @Autowired
    private ProcessedEventRepository processed;
    @Autowired
    private CartClient cartClient;
    @Autowired
    private OrderCache cache;

    /** What the code saw at each step: "step: no tx", "step: read-only tx" or "step: read-write tx". */
    private final List<String> seen = new ArrayList<>();

    @BeforeEach
    void setUp() {
        reset(orders, outboxRepository, processed, cartClient, cache);
        txManager.clear();
        seen.clear();
        when(orders.findByCustomerIdAndIdempotencyKey(anyString(), anyString())).thenAnswer(inv -> {
            record("find by key");
            return Optional.empty();
        });
        when(cartClient.getCart(anyString())).thenAnswer(inv -> {
            record("cart call");
            return TestData.cart();
        });
        when(orders.saveAndFlush(any())).thenAnswer(inv -> {
            record("save order");
            return inv.getArgument(0);
        });
        when(outboxRepository.save(any())).thenAnswer(inv -> {
            record("save outbox");
            return inv.getArgument(0);
        });
        when(cache.get(any())).thenReturn(Optional.empty());
    }

    private void record(String step) {
        String state = !TransactionSynchronizationManager.isActualTransactionActive() ? "no tx"
                : TransactionSynchronizationManager.isCurrentTransactionReadOnly() ? "read-only tx" : "read-write tx";
        seen.add(step + ": " + state);
    }

    @Test
    void placeOrderCallsCartOutsideAnyTransactionAndSavesOrderAndOutboxInOne() {
        PlaceOrderResult result = orderService.placeOrder("cust-1", "key-1", "token");

        assertThat(result.replayed()).isFalse();
        assertThat(seen).containsExactly(
                "find by key: read-only tx",
                "cart call: no tx",
                "save order: read-write tx",
                "save outbox: read-write tx");
        assertThat(txManager.events()).containsExactly(RO, "commit", RW, "commit");
    }

    @Test
    void duplicateKeyRollsBackThenReplaysInAFreshReadOutsideTheFailedTransaction() {
        Order winner = TestData.order("cust-1");
        when(orders.findByCustomerIdAndIdempotencyKey("cust-1", "key-1"))
                .thenReturn(Optional.empty())
                .thenAnswer(inv -> {
                    record("find winner");
                    return Optional.of(winner);
                });
        when(orders.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("duplicate key"));

        PlaceOrderResult result = orderService.placeOrder("cust-1", "key-1", "token");

        assertThat(result.replayed()).isTrue();
        assertThat(result.order().id()).isEqualTo(winner.getId());
        assertThat(txManager.events()).containsExactly(RO, "commit", RW, "rollback", RO, "commit");
        assertThat(seen).contains("find winner: read-only tx");
        verify(outboxRepository, never()).save(any());
    }

    @Test
    void outboxFailureRollsBackTheOrderAndReachesTheCaller() {
        when(outboxRepository.save(any())).thenThrow(new IllegalStateException("outbox insert failed"));

        assertThatThrownBy(() -> orderService.placeOrder("cust-1", "key-1", "token"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("outbox insert failed");
        // OutboxWriter joined the creator's transaction (MANDATORY), so its failure marks that one transaction
        // rollback-only, and the order insert is rolled back with it. Nothing is swallowed.
        assertThat(txManager.events()).containsExactly(RO, "commit", RW, "set rollback-only", "rollback");
        verify(cache, never()).put(any());
    }

    @Test
    void invalidCartItemIsRefusedBeforeAnyWriteTransaction() {
        when(cartClient.getCart("token")).thenReturn(new CartSnapshot(
                List.of(new CartItem("cornflakes", "Corn Flakes", null, 1)), null, null, null));

        assertThatThrownBy(() -> orderService.placeOrder("cust-1", "key-1", "token"))
                .isInstanceOf(CartUnavailableException.class);
        assertThat(txManager.events()).containsExactly(RO, "commit");
    }

    @Test
    void cartServiceDownFailsWithoutOpeningAWriteTransaction() {
        when(cartClient.getCart("token")).thenThrow(new CartUnavailableException("down", null));

        assertThatThrownBy(() -> orderService.placeOrder("cust-1", "key-1", "token"))
                .isInstanceOf(CartUnavailableException.class);
        assertThat(txManager.events()).containsExactly(RO, "commit");
    }

    @Test
    void getOrderFromTheCacheOpensNoTransaction() {
        OrderResponse cached = OrderResponse.from(TestData.order("cust-1"));
        when(cache.get(cached.id())).thenReturn(Optional.of(cached));

        orderService.getOrder("cust-1", cached.id());

        assertThat(txManager.events()).isEmpty();
    }

    @Test
    void getOrderCacheMissReadsInAReadOnlyTransaction() {
        Order order = TestData.order("cust-1");
        when(orders.findByIdAndCustomerId(order.getId(), "cust-1")).thenReturn(Optional.of(order));

        orderService.getOrder("cust-1", order.getId());

        assertThat(txManager.events()).containsExactly(RO, "commit");
    }

    @Test
    void refusedStatusChangeRollsBack() {
        Order order = TestData.order("cust-1");
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> orderService.changeStatus("admin-1", true, order.getId(), OrderStatus.SHIPPED))
                .isInstanceOf(InvalidOrderStatusTransitionException.class);
        assertThat(txManager.events()).containsExactly(RW, "rollback");
        verify(outboxRepository, never()).save(any());
    }

    @Test
    void itemReservedSavesProcessedEventAndOutboxInOneTransaction() {
        Order order = TestData.order("cust-1");
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));
        when(processed.save(any())).thenAnswer(inv -> {
            record("save processed event");
            return inv.getArgument(0);
        });

        reservations.onItemReserved("evt-1", order.getId(), "item.reserved");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(seen).containsExactly("save processed event: read-write tx", "save outbox: read-write tx");
        assertThat(txManager.events()).containsExactly(RW, "commit");
    }

    @Test
    void itemRejectedForACancelledOrderStillCommitsSoTheEventIsNotRetried() {
        Order order = TestData.order("cust-1");
        order.moveTo(OrderStatus.CANCELLED, TestData.NOW);
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));

        reservations.onItemRejected("evt-2", order.getId(), "Out of stock", "item.rejected");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(txManager.events()).containsExactly(RW, "commit");
        verify(processed).save(any());
        verify(outboxRepository, never()).save(any());
    }

    @Test
    void outboxWriteOutsideATransactionIsRefused() {
        assertThatThrownBy(() -> outboxWriter.add("order.created", "OrderCreated", "id", new BigDecimal("1")))
                .isInstanceOf(IllegalTransactionStateException.class);
        verify(outboxRepository, never()).save(any());
    }
}

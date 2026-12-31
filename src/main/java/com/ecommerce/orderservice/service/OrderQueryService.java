package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.model.OrderResponse;
import com.ecommerce.orderservice.model.PageResponse;
import com.ecommerce.orderservice.repository.OrderRepository;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/**
 * Database reads for orders. The whole class is {@code readOnly}: each call gets a short read-only transaction, so
 * Hibernate skips dirty checking and flushing, the lazy items load inside it, and the connection goes back to the pool
 * as soon as the method returns. Nothing here may write. Callers that also hit Redis or cart service do that outside,
 * in {@link OrderService}, so a cache hit or a slow cart call never holds a connection.
 */
@Service
@Transactional(readOnly = true)
public class OrderQueryService {

    private final OrderRepository orders;

    public OrderQueryService(OrderRepository orders) {
        this.orders = orders;
    }

    /** The order already made for this Idempotency-Key, with the hash of the cart it was made from. */
    public Optional<StoredOrder> findByIdempotencyKey(String customerId, String idempotencyKey) {
        return orders.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey)
                .map(order -> new StoredOrder(OrderResponse.from(order), order.getRequestHash()));
    }

    public Optional<OrderResponse> findForCustomer(String customerId, UUID orderId) {
        return orders.findByIdAndCustomerId(orderId, customerId).map(OrderResponse::from);
    }

    public PageResponse<OrderResponse> listForCustomer(String customerId, Pageable pageable) {
        return PageResponse.from(orders.findByCustomerId(customerId, pageable).map(OrderResponse::from));
    }

    /** An order found by its Idempotency-Key, with the hash of the cart it was made from. */
    public record StoredOrder(OrderResponse order, String requestHash) {
    }
}

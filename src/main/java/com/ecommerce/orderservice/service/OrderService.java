package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.exception.InvalidOrderStatusTransitionException;
import com.ecommerce.orderservice.exception.OrderNotFoundException;
import com.ecommerce.orderservice.kafka.OrderCreatedEvent;
import com.ecommerce.orderservice.kafka.OrderStatusChangedEvent;
import com.ecommerce.orderservice.model.CreateOrderRequest;
import com.ecommerce.orderservice.model.Order;
import com.ecommerce.orderservice.model.OrderItem;
import com.ecommerce.orderservice.model.OrderResponse;
import com.ecommerce.orderservice.model.OrderStatus;
import com.ecommerce.orderservice.repository.OrderRepository;
import java.math.BigDecimal;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderRepository orderRepository;
    private final ApplicationEventPublisher eventPublisher;

    @Transactional
    public OrderResponse createOrder(CreateOrderRequest request) {
        Order order = new Order();
        order.setCustomerId(request.customerId());
        order.setStatus(OrderStatus.CREATED);

        BigDecimal total = BigDecimal.ZERO;
        for (var itemRequest : request.items()) {
            OrderItem item = new OrderItem();
            item.setCatalogItemId(itemRequest.catalogItemId());
            item.setQuantity(itemRequest.quantity());
            item.setUnitPrice(itemRequest.unitPrice());
            order.addItem(item);
            total = total.add(itemRequest.unitPrice().multiply(BigDecimal.valueOf(itemRequest.quantity())));
        }
        order.setTotalAmount(total);

        Order saved = orderRepository.save(order);
        eventPublisher.publishEvent(OrderCreatedEvent.from(saved));
        log.info("Order {} created for customer {}", saved.getId(), saved.getCustomerId());
        return OrderResponse.from(saved);
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrder(UUID orderId) {
        return OrderResponse.from(findOrder(orderId));
    }

    @Transactional(readOnly = true)
    public Page<OrderResponse> getOrdersByCustomer(String customerId, Pageable pageable) {
        return orderRepository.findByCustomerId(customerId, pageable).map(OrderResponse::from);
    }

    @Transactional
    public OrderResponse updateStatus(UUID orderId, OrderStatus targetStatus) {
        Order order = findOrder(orderId);
        OrderStatus previousStatus = order.getStatus();
        if (!previousStatus.canTransitionTo(targetStatus)) {
            throw new InvalidOrderStatusTransitionException(previousStatus, targetStatus);
        }
        order.setStatus(targetStatus);
        Order saved = orderRepository.saveAndFlush(order);
        eventPublisher.publishEvent(OrderStatusChangedEvent.from(saved, previousStatus));
        log.info("Order {} status changed from {} to {}", orderId, previousStatus, targetStatus);
        return OrderResponse.from(saved);
    }

    private Order findOrder(UUID orderId) {
        return orderRepository.findById(orderId).orElseThrow(() -> new OrderNotFoundException(orderId));
    }
}

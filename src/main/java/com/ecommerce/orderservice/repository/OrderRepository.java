package com.ecommerce.orderservice.repository;

import com.ecommerce.orderservice.model.Order;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<Order, UUID> {

    Optional<Order> findByCustomerIdAndIdempotencyKey(String customerId, String idempotencyKey);

    Optional<Order> findByIdAndCustomerId(UUID id, String customerId);

    Page<Order> findByCustomerId(String customerId, Pageable pageable);
}

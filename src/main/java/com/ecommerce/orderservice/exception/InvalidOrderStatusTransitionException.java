package com.ecommerce.orderservice.exception;

import com.ecommerce.orderservice.model.OrderStatus;

import java.util.UUID;

public class InvalidOrderStatusTransitionException extends RuntimeException {

    public InvalidOrderStatusTransitionException(UUID id, OrderStatus from, OrderStatus to) {
        super("Order " + id + " can't move from " + from + " to " + to);
    }
}

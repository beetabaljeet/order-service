package com.ecommerce.orderservice.exception;

import com.ecommerce.orderservice.model.OrderStatus;

public class InvalidOrderStatusTransitionException extends RuntimeException {

    public InvalidOrderStatusTransitionException(OrderStatus current, OrderStatus target) {
        super("Cannot change order status from " + current + " to " + target);
    }
}

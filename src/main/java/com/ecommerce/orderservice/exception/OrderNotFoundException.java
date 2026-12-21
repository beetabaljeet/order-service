package com.ecommerce.orderservice.exception;

import java.util.UUID;

/** Also used when the order belongs to another customer, so ids of other customers' orders are not revealed. */
public class OrderNotFoundException extends RuntimeException {

    public OrderNotFoundException(UUID id) {
        super("Order " + id + " not found");
    }
}

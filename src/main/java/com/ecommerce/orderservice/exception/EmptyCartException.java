package com.ecommerce.orderservice.exception;

public class EmptyCartException extends RuntimeException {

    public EmptyCartException() {
        super("The cart is empty, so there is nothing to order");
    }
}

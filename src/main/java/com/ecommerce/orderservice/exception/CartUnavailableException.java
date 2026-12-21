package com.ecommerce.orderservice.exception;

/** Cart service could not be reached or answered with an error. Checkout fails with 503 and can be retried. */
public class CartUnavailableException extends RuntimeException {

    public CartUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}

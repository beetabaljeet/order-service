package com.ecommerce.orderservice.exception;

/** The Idempotency-Key was already used for a checkout of a different cart. */
public class IdempotencyKeyReusedException extends RuntimeException {

    public IdempotencyKeyReusedException() {
        super("This Idempotency-Key was already used for a different cart; send a new key for a new checkout");
    }
}

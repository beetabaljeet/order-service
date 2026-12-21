package com.ecommerce.orderservice.model;

/** The order, and whether it already existed for this Idempotency-Key (a repeated request). */
public record PlaceOrderResult(OrderResponse order, boolean replayed) {
}

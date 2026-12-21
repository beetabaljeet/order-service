package com.ecommerce.orderservice.exception;

import com.ecommerce.orderservice.model.OrderStatus;

public class StatusNotSettableException extends RuntimeException {

    public StatusNotSettableException(OrderStatus status) {
        super(status + " is set only by catalog's reservation events, not through the API");
    }
}

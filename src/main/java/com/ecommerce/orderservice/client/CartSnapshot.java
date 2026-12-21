package com.ecommerce.orderservice.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.List;

/** Response of cart service GET /cart: items with current prices and the cart totals. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CartSnapshot(List<CartItem> items, BigDecimal subtotal, BigDecimal tax, BigDecimal total) {

    public boolean isEmpty() {
        return items == null || items.isEmpty();
    }
}

package com.ecommerce.orderservice.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;

/** One line of the cart as cart service returns it. "product" is the catalog item id. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CartItem(String product, String title, BigDecimal unitPrice, int quantity) {
}

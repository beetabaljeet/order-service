package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.client.CartItem;
import com.ecommerce.orderservice.client.CartSnapshot;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/**
 * Fingerprint of what a checkout buys, stored with its Idempotency-Key. POST /orders has no body, so the request
 * is the cart: each product id with its quantity. Prices and line order are left out, so a retry is still the
 * same request if catalog changed a price or the cart listed the lines in another order in between.
 */
public final class RequestHash {

    private RequestHash() {
    }

    /** SHA-256 as 64 lowercase hex characters. */
    public static String of(CartSnapshot cart) {
        List<CartItem> items = cart.items() == null ? List.of() : cart.items();
        StringBuilder canonical = new StringBuilder();
        items.stream()
                .sorted(Comparator.comparing((CartItem i) -> String.valueOf(i.product())).thenComparingInt(CartItem::quantity))
                .forEach(i -> canonical.append(i.product()).append('\u0000').append(i.quantity()).append('\n'));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}

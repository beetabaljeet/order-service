package com.ecommerce.orderservice.client;

import com.ecommerce.orderservice.exception.CartUnavailableException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

/**
 * Calls cart service GET /cart at checkout, forwarding the customer's own access token so cart service
 * returns that customer's cart (cart:user:{userId}). Order service never reads or writes cart data itself.
 * The HTTP call is the {@link CartApi} interface; this class turns its failures into
 * {@link CartUnavailableException} (503 to the caller).
 */
@Component
public class CartClient {

    private final CartApi cartApi;

    public CartClient(CartApi cartApi) {
        this.cartApi = cartApi;
    }

    public CartSnapshot getCart(String bearerToken) {
        try {
            CartSnapshot cart = cartApi.getCart("Bearer " + bearerToken);
            if (cart == null) {
                throw new CartUnavailableException("Cart service returned an empty body", null);
            }
            return cart;
        } catch (RestClientException e) {
            throw new CartUnavailableException("Could not read the cart from cart service", e);
        }
    }
}

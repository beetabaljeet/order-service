package com.ecommerce.orderservice.client;

import com.ecommerce.orderservice.exception.CartUnavailableException;

import com.ecommerce.orderservice.config.CorrelationIdFilter;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Calls cart service GET /cart at checkout, forwarding the customer's own access token so cart service
 * returns that customer's cart (cart:user:{userId}). Order service never reads or writes cart data itself.
 */
@Component
public class CartClient {

    private final RestClient restClient;

    public CartClient(@Qualifier("cartRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    public CartSnapshot getCart(String bearerToken) {
        try {
            CartSnapshot cart = restClient.get()
                    .uri("/cart")
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(h -> {
                        h.set(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken);
                        String correlationId = MDC.get(CorrelationIdFilter.MDC_KEY);
                        if (correlationId != null) {
                            h.set(CorrelationIdFilter.HEADER, correlationId);
                        }
                    })
                    .retrieve()
                    .body(CartSnapshot.class);
            if (cart == null) {
                throw new CartUnavailableException("Cart service returned an empty body", null);
            }
            return cart;
        } catch (RestClientException e) {
            throw new CartUnavailableException("Could not read the cart from cart service", e);
        }
    }
}

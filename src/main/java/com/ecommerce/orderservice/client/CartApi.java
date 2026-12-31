package com.ecommerce.orderservice.client;

import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * Declarative HTTP interface for cart service (Spring Framework 6 HTTP interface client).
 * Spring builds the implementation in {@link CartClientConfig} on top of the {@code cartRestClient} bean,
 * so the base URL, timeouts and the correlation id interceptor all apply.
 */
@HttpExchange(url = "/cart", accept = "application/json")
public interface CartApi {

    /** GET /cart for the customer that the bearer token belongs to. */
    @GetExchange
    CartSnapshot getCart(@RequestHeader(HttpHeaders.AUTHORIZATION) String authorization);
}

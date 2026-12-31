package com.ecommerce.orderservice.client;

import com.ecommerce.orderservice.config.CorrelationIdFilter;
import com.ecommerce.orderservice.exception.CartUnavailableException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withUnauthorizedRequest;

/** Runs CartClient through the real CartApi HTTP interface proxy, against a mock cart service. */
class CartClientTest {

    private static final String CART_JSON = """
            {"items":[{"product":"cornflakes","title":"Corn Flakes","unitPrice":2.52,"quantity":2},
                      {"product":"weetabix","title":"Weetabix","unitPrice":9.98,"quantity":1}],
             "subtotal":15.02,"tax":1.88,"total":16.90}""";

    private MockRestServiceServer server;
    private CartClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder()
                .baseUrl("http://cart-service")
                .requestInterceptor(new CorrelationIdInterceptor());
        server = MockRestServiceServer.bindTo(builder).build();
        client = new CartClient(CartClientConfig.createCartApi(builder.build()));
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void readsTheCartWithTheCustomersToken() {
        server.expect(requestTo("http://cart-service/cart"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer user-token"))
                .andExpect(header("Accept", MediaType.APPLICATION_JSON_VALUE))
                .andRespond(withSuccess(CART_JSON, MediaType.APPLICATION_JSON));

        CartSnapshot cart = client.getCart("user-token");

        assertThat(cart.items()).hasSize(2);
        assertThat(cart.items().get(0).product()).isEqualTo("cornflakes");
        assertThat(cart.items().get(0).unitPrice()).isEqualByComparingTo("2.52");
        assertThat(cart.tax()).isEqualByComparingTo("1.88");
        server.verify();
    }

    @Test
    void forwardsTheCorrelationId() {
        MDC.put(CorrelationIdFilter.MDC_KEY, "abc-123");
        server.expect(requestTo("http://cart-service/cart"))
                .andExpect(header(CorrelationIdFilter.HEADER, "abc-123"))
                .andRespond(withSuccess(CART_JSON, MediaType.APPLICATION_JSON));

        client.getCart("t");

        server.verify();
    }

    @Test
    void sendsNoCorrelationIdWhenThereIsNone() {
        server.expect(requestTo("http://cart-service/cart"))
                .andExpect(headerDoesNotExist(CorrelationIdFilter.HEADER))
                .andRespond(withSuccess(CART_JSON, MediaType.APPLICATION_JSON));

        client.getCart("t");

        server.verify();
    }

    @Test
    void emptyBodyMeansCartUnavailable() {
        server.expect(requestTo("http://cart-service/cart")).andRespond(withSuccess());

        assertThatThrownBy(() -> client.getCart("t"))
                .isInstanceOf(CartUnavailableException.class)
                .hasMessageContaining("empty body");
    }

    @Test
    void serverErrorMeansCartUnavailable() {
        server.expect(requestTo("http://cart-service/cart")).andRespond(withServerError());

        assertThatThrownBy(() -> client.getCart("t")).isInstanceOf(CartUnavailableException.class);
    }

    @Test
    void rejectedTokenMeansCartUnavailable() {
        server.expect(requestTo("http://cart-service/cart")).andRespond(withUnauthorizedRequest());

        assertThatThrownBy(() -> client.getCart("t")).isInstanceOf(CartUnavailableException.class);
    }

    @Test
    void connectionFailureMeansCartUnavailable() {
        server.expect(requestTo("http://cart-service/cart")).andRespond(request -> {
            throw new IOException("Connection refused");
        });

        assertThatThrownBy(() -> client.getCart("t")).isInstanceOf(CartUnavailableException.class);
    }
}

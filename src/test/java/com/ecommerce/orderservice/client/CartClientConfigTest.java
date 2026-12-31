package com.ecommerce.orderservice.client;

import com.ecommerce.orderservice.config.AppProperties;
import com.ecommerce.orderservice.exception.CartUnavailableException;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.web.client.RestClientAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.client.ResourceAccessException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Checks the Spring wiring: cartRestClient, the CartApi proxy on top of it, and CartClient. No Docker needed. */
class CartClientConfigTest {

    @Configuration
    @EnableConfigurationProperties(AppProperties.class)
    @Import({CartClientConfig.class, CartClient.class})
    static class Wiring {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(RestClientAutoConfiguration.class))
            .withUserConfiguration(Wiring.class)
            .withPropertyValues("app.cart.base-url=http://cart-service");

    @Test
    void buildsTheCartApiProxyAndClient() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(CartApi.class);
            assertThat(context).hasSingleBean(CartClient.class);
            assertThat(context).hasBean("cartRestClient");
        });
    }

    @Test
    void usesTheConfiguredBaseUrlAndMapsConnectionErrors() {
        // Nothing listens on port 1, so the call fails fast through the configured base URL.
        runner.withPropertyValues("app.cart.base-url=http://127.0.0.1:1", "app.cart.connect-timeout=500ms")
                .run(context -> assertThatThrownBy(() -> context.getBean(CartClient.class).getCart("t"))
                        .isInstanceOf(CartUnavailableException.class)
                        .cause()
                        .isInstanceOf(ResourceAccessException.class)
                        .hasMessageContaining("http://127.0.0.1:1/cart"));
    }
}

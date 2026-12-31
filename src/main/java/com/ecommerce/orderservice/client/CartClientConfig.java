package com.ecommerce.orderservice.client;

import com.ecommerce.orderservice.config.AppProperties;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.ClientHttpRequestFactorySettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

@Configuration
public class CartClientConfig {

    /** RestClient for cart service with short timeouts, so a slow cart service can't hold checkout threads. */
    @Bean
    RestClient cartRestClient(RestClient.Builder builder, AppProperties properties) {
        AppProperties.Cart cart = properties.cart();
        ClientHttpRequestFactorySettings settings = ClientHttpRequestFactorySettings.defaults()
                .withConnectTimeout(cart.connectTimeout())
                .withReadTimeout(cart.readTimeout());
        return builder
                .baseUrl(cart.baseUrl())
                .requestFactory(ClientHttpRequestFactoryBuilder.detect().build(settings))
                .requestInterceptor(new CorrelationIdInterceptor())
                .build();
    }

    /** The {@link CartApi} HTTP interface, backed by {@code cartRestClient}. */
    @Bean
    CartApi cartApi(@Qualifier("cartRestClient") RestClient cartRestClient) {
        return createCartApi(cartRestClient);
    }

    static CartApi createCartApi(RestClient restClient) {
        return HttpServiceProxyFactory
                .builderFor(RestClientAdapter.create(restClient))
                .build()
                .createClient(CartApi.class);
    }
}

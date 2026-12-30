package com.ecommerce.orderservice.security;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Order service is an OAuth2 resource server for Keycloak realm {@code shop}. Every /orders call needs a valid access
 * token: RS256 signature with the realm's public keys (found through
 * {@code spring.security.oauth2.resourceserver.jwt.issuer-uri}, key picked by kid), expiry, and {@code iss} equal to
 * that realm. The token's subject is the customer id. Realm roles ({@code realm_access.roles}) become
 * {@code ROLE_<role>} and scopes stay {@code SCOPE_<scope>}, see {@link KeycloakRealmRoleConverter}; moving an order to
 * PROCESSING, SHIPPED or DELIVERED needs the realm role {@code admin} ({@code app.security.admin-role}), the same role
 * the api-gateway checks. The old scope {@code orders.admin} no longer counts.
 */
@Configuration
@EnableConfigurationProperties(SecurityProperties.class)
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/actuator/health/**", "/actuator/health", "/actuator/info").permitAll()
                        .requestMatchers("/orders/**", "/orders").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(keycloakAuthenticationConverter())));
        return http.build();
    }

    static JwtAuthenticationConverter keycloakAuthenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(new KeycloakRealmRoleConverter());
        return converter;
    }
}

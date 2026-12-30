package com.ecommerce.orderservice.security;

import com.ecommerce.orderservice.TestData;
import com.ecommerce.orderservice.TestJwtDecoderConfig;
import com.ecommerce.orderservice.TestTokens;
import com.ecommerce.orderservice.controller.OrderController;
import com.ecommerce.orderservice.model.OrderResponse;
import com.ecommerce.orderservice.model.OrderStatus;
import com.ecommerce.orderservice.service.OrderService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real signed tokens through the real security chain: shaped like Keycloak's, checked by an RS256 decoder that
 * trusts only the test key and the realm's issuer. Proves the customer id is the token's sub and that only the
 * realm role admin counts as admin.
 */
@WebMvcTest(OrderController.class)
@Import({SecurityConfig.class, TestJwtDecoderConfig.class})
class KeycloakTokenTest {

    private static final String PROCESSING = "{\"status\":\"PROCESSING\"}";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private OrderService orderService;

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    @Test
    void customerTokenReadsTheirOrderBySub() throws Exception {
        OrderResponse order = OrderResponse.from(TestData.order(TestTokens.CUSTOMER_SUB));
        when(orderService.getOrder(TestTokens.CUSTOMER_SUB, order.id())).thenReturn(order);

        mvc.perform(get("/orders/" + order.id()).header(HttpHeaders.AUTHORIZATION, bearer(TestTokens.customer())))
                .andExpect(status().isOk());
        verify(orderService).getOrder(TestTokens.CUSTOMER_SUB, order.id());
    }

    @Test
    void adminRealmRoleIsPassedOnAsAdmin() throws Exception {
        OrderResponse order = OrderResponse.from(TestData.order("cust-1"));
        when(orderService.changeStatus(TestTokens.ADMIN_SUB, true, order.id(), OrderStatus.PROCESSING)).thenReturn(order);

        mvc.perform(patch("/orders/" + order.id() + "/status").header(HttpHeaders.AUTHORIZATION, bearer(TestTokens.admin()))
                        .contentType(MediaType.APPLICATION_JSON).content(PROCESSING))
                .andExpect(status().isOk());
        verify(orderService).changeStatus(TestTokens.ADMIN_SUB, true, order.id(), OrderStatus.PROCESSING);
    }

    @Test
    void customerTokenIsNotAdmin() throws Exception {
        OrderResponse order = OrderResponse.from(TestData.order(TestTokens.CUSTOMER_SUB));
        when(orderService.changeStatus(TestTokens.CUSTOMER_SUB, false, order.id(), OrderStatus.PROCESSING))
                .thenReturn(order);

        mvc.perform(patch("/orders/" + order.id() + "/status")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestTokens.customer()))
                        .contentType(MediaType.APPLICATION_JSON).content(PROCESSING))
                .andExpect(status().isOk());
        verify(orderService).changeStatus(TestTokens.CUSTOMER_SUB, false, order.id(), OrderStatus.PROCESSING);
    }

    @Test
    void oldOrdersAdminScopeAloneIsNoLongerAdmin() throws Exception {
        UUID id = UUID.randomUUID();
        when(orderService.changeStatus(TestTokens.ADMIN_SUB, false, id, OrderStatus.PROCESSING))
                .thenReturn(OrderResponse.from(TestData.order("cust-1")));

        mvc.perform(patch("/orders/" + id + "/status")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestTokens.adminScopeOnly("orders.admin")))
                        .contentType(MediaType.APPLICATION_JSON).content(PROCESSING))
                .andExpect(status().isOk());
        verify(orderService).changeStatus(TestTokens.ADMIN_SUB, false, id, OrderStatus.PROCESSING);
    }

    @Test
    void badTokensAre401() throws Exception {
        for (String token : List.of(TestTokens.expired(), TestTokens.forged(), TestTokens.otherIssuer(),
                TestTokens.oldHs256(), "not-a-jwt")) {
            mvc.perform(get("/orders").header(HttpHeaders.AUTHORIZATION, bearer(token)))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(get("/orders")).andExpect(status().isUnauthorized());
        verifyNoInteractions(orderService);
    }
}

package com.ecommerce.orderservice.controller;

import com.ecommerce.orderservice.TestData;
import com.ecommerce.orderservice.exception.CartUnavailableException;
import com.ecommerce.orderservice.security.SecurityConfig;
import com.ecommerce.orderservice.exception.EmptyCartException;
import com.ecommerce.orderservice.exception.IdempotencyKeyReusedException;
import com.ecommerce.orderservice.controller.OrderController;
import com.ecommerce.orderservice.exception.OrderNotFoundException;
import com.ecommerce.orderservice.model.OrderResponse;
import com.ecommerce.orderservice.service.OrderService;
import com.ecommerce.orderservice.model.OrderStatus;
import com.ecommerce.orderservice.model.PlaceOrderResult;
import com.ecommerce.orderservice.exception.StatusNotSettableException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(OrderController.class)
@Import(SecurityConfig.class)
class OrderControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private OrderService orderService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Test
    void placeOrderAnswers202WithTheOrderAndItsLocation() throws Exception {
        OrderResponse order = OrderResponse.from(TestData.order("cust-1"));
        when(orderService.placeOrder(eq("cust-1"), eq("key-1"), any())).thenReturn(new PlaceOrderResult(order, false));

        mvc.perform(post("/orders").header("Idempotency-Key", "key-1").with(jwt().jwt(j -> j.subject("cust-1"))))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Location", "http://localhost/orders/" + order.id()))
                .andExpect(header().string("Idempotent-Replayed", "false"))
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.total").value(16.90));
    }

    @Test
    void reusedIdempotencyKeyWithADifferentCartIs422() throws Exception {
        when(orderService.placeOrder(any(), any(), any())).thenThrow(new IdempotencyKeyReusedException());

        mvc.perform(post("/orders").header("Idempotency-Key", "key-1").with(jwt()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("different cart")));
    }

    @Test
    void placeOrderForwardsTheCustomersToken() throws Exception {
        OrderResponse order = OrderResponse.from(TestData.order("cust-1"));
        when(orderService.placeOrder(any(), any(), any())).thenReturn(new PlaceOrderResult(order, true));

        mvc.perform(post("/orders").header("Idempotency-Key", "key-1")
                        .with(jwt().jwt(j -> j.subject("cust-1").tokenValue("the-token"))))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Idempotent-Replayed", "true"));

        verify(orderService).placeOrder("cust-1", "key-1", "the-token");
    }

    @Test
    void ordersNeedAToken() throws Exception {
        mvc.perform(post("/orders").header("Idempotency-Key", "key-1"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/orders/" + UUID.randomUUID()))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(orderService);
    }

    @Test
    void missingIdempotencyKeyIsABadRequest() throws Exception {
        mvc.perform(post("/orders").with(jwt()))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(orderService);
    }

    @Test
    void tooLongIdempotencyKeyIsABadRequest() throws Exception {
        mvc.perform(post("/orders").header("Idempotency-Key", "x".repeat(101)).with(jwt()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void emptyCartIs422() throws Exception {
        when(orderService.placeOrder(any(), any(), any())).thenThrow(new EmptyCartException());

        mvc.perform(post("/orders").header("Idempotency-Key", "key-1").with(jwt()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.detail").value("The cart is empty, so there is nothing to order"));
    }

    @Test
    void cartServiceDownIs503() throws Exception {
        when(orderService.placeOrder(any(), any(), any())).thenThrow(new CartUnavailableException("down", null));

        mvc.perform(post("/orders").header("Idempotency-Key", "key-1").with(jwt()))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void unknownOrderIs404() throws Exception {
        UUID id = UUID.randomUUID();
        when(orderService.getOrder("cust-1", id)).thenThrow(new OrderNotFoundException(id));

        mvc.perform(get("/orders/" + id).with(jwt().jwt(j -> j.subject("cust-1"))))
                .andExpect(status().isNotFound());
    }

    @Test
    void customerCancelIsPassedOnAsNotAdmin() throws Exception {
        OrderResponse order = OrderResponse.from(TestData.order("cust-1"));
        when(orderService.changeStatus("cust-1", false, order.id(), OrderStatus.CANCELLED)).thenReturn(order);

        mvc.perform(patch("/orders/" + order.id() + "/status").with(jwt().jwt(j -> j.subject("cust-1")))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"CANCELLED\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void adminScopeIsPassedOn() throws Exception {
        OrderResponse order = OrderResponse.from(TestData.order("cust-1"));
        when(orderService.changeStatus("ops-1", true, order.id(), OrderStatus.PROCESSING)).thenReturn(order);

        mvc.perform(patch("/orders/" + order.id() + "/status")
                        .with(jwt().jwt(j -> j.subject("ops-1")).authorities(new SimpleGrantedAuthority("SCOPE_orders.admin")))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"PROCESSING\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void confirmedThroughTheApiIs422() throws Exception {
        UUID id = UUID.randomUUID();
        when(orderService.changeStatus(any(), eq(false), eq(id), eq(OrderStatus.CONFIRMED)))
                .thenThrow(new StatusNotSettableException(OrderStatus.CONFIRMED));

        mvc.perform(patch("/orders/" + id + "/status").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"CONFIRMED\"}"))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    void unknownStatusIsABadRequest() throws Exception {
        mvc.perform(patch("/orders/" + UUID.randomUUID() + "/status").with(jwt())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"LOST\"}"))
                .andExpect(status().isBadRequest());
    }
}

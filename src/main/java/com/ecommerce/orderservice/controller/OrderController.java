package com.ecommerce.orderservice.controller;

import com.ecommerce.orderservice.model.OrderResponse;
import com.ecommerce.orderservice.model.PageResponse;
import com.ecommerce.orderservice.model.PlaceOrderResult;
import com.ecommerce.orderservice.model.UpdateOrderStatusRequest;
import com.ecommerce.orderservice.security.SecurityProperties;
import com.ecommerce.orderservice.service.OrderService;

import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/orders")
public class OrderController {

    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    public static final String REPLAYED = "Idempotent-Replayed";

    private final OrderService orderService;
    /** Spring authority of the Keycloak realm role that may move orders on, ROLE_admin by default. */
    private final String adminAuthority;

    public OrderController(OrderService orderService, SecurityProperties security) {
        this.orderService = orderService;
        this.adminAuthority = security.adminAuthority();
    }

    /** Checkout from the customer's cart. Answers 202 with the PENDING order; the status changes once catalog replies. */
    @PostMapping
    public ResponseEntity<OrderResponse> placeOrder(@RequestHeader(IDEMPOTENCY_KEY) String idempotencyKey,
                                                    JwtAuthenticationToken auth) {
        if (idempotencyKey.isBlank() || idempotencyKey.length() > 100) {
            throw new IllegalArgumentException("Idempotency-Key must be 1 to 100 characters");
        }
        PlaceOrderResult result = orderService.placeOrder(auth.getName(), idempotencyKey, auth.getToken().getTokenValue());
        URI location = ServletUriComponentsBuilder.fromCurrentRequest().path("/{id}").buildAndExpand(result.order().id()).toUri();
        return ResponseEntity.accepted()
                .location(location)
                .header(REPLAYED, String.valueOf(result.replayed()))
                .body(result.order());
    }

    @GetMapping("/{id}")
    public OrderResponse getOrder(@PathVariable UUID id, Authentication auth) {
        return orderService.getOrder(auth.getName(), id);
    }

    @GetMapping
    public PageResponse<OrderResponse> listOrders(
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable,
            Authentication auth) {
        return orderService.listOrders(auth.getName(), pageable);
    }

    @PatchMapping("/{id}/status")
    public OrderResponse changeStatus(@PathVariable UUID id, @Valid @RequestBody UpdateOrderStatusRequest request,
                                      Authentication auth) {
        boolean admin = auth.getAuthorities().stream().anyMatch(a -> adminAuthority.equals(a.getAuthority()));
        return orderService.changeStatus(auth.getName(), admin, id, request.status());
    }
}

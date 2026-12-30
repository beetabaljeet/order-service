package com.ecommerce.orderservice.model;

import com.ecommerce.orderservice.exception.InvalidOrderStatusTransitionException;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.BatchSize;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "orders")
public class Order {

    @Id
    private UUID id;

    @Column(nullable = false)
    private String customerId;

    @Column(nullable = false)
    private String idempotencyKey;

    /** RequestHash of the cart this order was made from; null for orders placed before it was stored. */
    private String requestHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private OrderStatus status;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("lineNo ASC")
    @BatchSize(size = 50)
    private List<OrderItem> items = new ArrayList<>();

    @Column(nullable = false)
    private BigDecimal subtotal;

    @Column(nullable = false)
    private BigDecimal tax;

    @Column(nullable = false)
    private BigDecimal total;

    private String rejectReason;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    protected Order() {
        // for JPA
    }

    public Order(UUID id, String customerId, String idempotencyKey, String requestHash, BigDecimal tax, Instant now) {
        this.id = id;
        this.customerId = customerId;
        this.idempotencyKey = idempotencyKey;
        this.requestHash = requestHash;
        this.status = OrderStatus.PENDING;
        this.subtotal = BigDecimal.ZERO;
        this.tax = tax;
        this.total = tax;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public void addItem(String catalogItemId, String title, BigDecimal unitPrice, int quantity) {
        OrderItem item = new OrderItem(this, items.size() + 1, catalogItemId, title, unitPrice, quantity);
        items.add(item);
        subtotal = subtotal.add(item.getLineTotal());
        total = subtotal.add(tax);
    }

    /** Moves to the next status, or throws if the lifecycle doesn't allow it. */
    public void moveTo(OrderStatus next, Instant now) {
        if (!status.canMoveTo(next)) {
            throw new InvalidOrderStatusTransitionException(id, status, next);
        }
        status = next;
        updatedAt = now;
    }

    public void reject(String reason, Instant now) {
        moveTo(OrderStatus.REJECTED, now);
        rejectReason = reason;
    }

    public UUID getId() {
        return id;
    }

    public String getCustomerId() {
        return customerId;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getRequestHash() {
        return requestHash;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public List<OrderItem> getItems() {
        return items;
    }

    public BigDecimal getSubtotal() {
        return subtotal;
    }

    public BigDecimal getTax() {
        return tax;
    }

    public BigDecimal getTotal() {
        return total;
    }

    public String getRejectReason() {
        return rejectReason;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}

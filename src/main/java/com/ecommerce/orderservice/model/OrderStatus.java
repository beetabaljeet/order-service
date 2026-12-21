package com.ecommerce.orderservice.model;

import java.util.EnumSet;
import java.util.Set;

/**
 * Order lifecycle.
 * <pre>
 * PENDING ──item.reserved──▶ CONFIRMED ──▶ PROCESSING ──▶ SHIPPED ──▶ DELIVERED
 *    │                           │
 *    ├──item.rejected──▶ REJECTED │
 *    └──────cancel──────▶ CANCELLED ◀┘
 * </pre>
 * CONFIRMED and REJECTED are set only by catalog's events, never through the API.
 */
public enum OrderStatus {
    PENDING, CONFIRMED, REJECTED, PROCESSING, SHIPPED, DELIVERED, CANCELLED;

    /** Statuses that only catalog's reservation events may set. */
    public static final Set<OrderStatus> EVENT_ONLY = EnumSet.of(CONFIRMED, REJECTED);

    public boolean canMoveTo(OrderStatus next) {
        return switch (this) {
            case PENDING -> next == CONFIRMED || next == REJECTED || next == CANCELLED;
            case CONFIRMED -> next == PROCESSING || next == CANCELLED;
            case PROCESSING -> next == SHIPPED;
            case SHIPPED -> next == DELIVERED;
            case REJECTED, DELIVERED, CANCELLED -> false;
        };
    }
}

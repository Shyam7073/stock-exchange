package com.shyam.exchange.engine;

/**
 * Order statuses as the engine sees them. PENDING_NEW is deliberately absent:
 * it exists only in the gateway, before the engine has received the order.
 */
public enum OrderStatus {
    NEW,
    PARTIALLY_FILLED,
    FILLED,
    CANCELLED,
    REJECTED
}

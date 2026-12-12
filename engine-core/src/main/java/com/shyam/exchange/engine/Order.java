package com.shyam.exchange.engine;

import java.util.Objects;

/**
 * One order inside the matching engine.
 *
 * Mutable on purpose: filledQty and status change on every fill, and creating a
 * new object per fill would add garbage to the hot path. The engine is single-threaded,
 * so no synchronization is needed.
 */
public class Order {

    private final long orderId;
    private final long userId;
    private final String symbol;
    private final Side side;
    private final OrderType type;
    private final TimeInForce timeInForce;
    private final long price;      // paise; always 0 for MARKET orders
    private final long quantity;   // share count
    private final long sequence;   // assigned by the engine; gives time priority

    private long filledQty;
    private OrderStatus status;

    public Order(long orderId, long userId, String symbol, Side side, OrderType type,
                 TimeInForce timeInForce, long price, long quantity, long sequence) {
        this.symbol = Objects.requireNonNull(symbol, "symbol");
        this.side = Objects.requireNonNull(side, "side");
        this.type = Objects.requireNonNull(type, "type");
        this.timeInForce = Objects.requireNonNull(timeInForce, "timeInForce");

        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be > 0, was " + quantity);
        }
        if (type == OrderType.LIMIT && price <= 0) {
            throw new IllegalArgumentException("LIMIT order price must be > 0, was " + price);
        }
        if (type == OrderType.MARKET && price != 0) {
            throw new IllegalArgumentException("MARKET order must have price 0, was " + price);
        }

        this.orderId = orderId;
        this.userId = userId;
        this.price = price;
        this.quantity = quantity;
        this.sequence = sequence;
        this.filledQty = 0;
        this.status = OrderStatus.NEW;
    }

    /**
     * Records that qty shares of this order traded.
     *
     * @throws IllegalArgumentException if qty is not positive or exceeds the remaining quantity
     * @throws IllegalStateException    if the order is no longer open
     */
    public void fill(long qty) {
        if (!isOpen()) {
            throw new IllegalStateException("cannot fill order " + orderId + " in status " + status);
        }
        if (qty <= 0) {
            throw new IllegalArgumentException("fill qty must be > 0, was " + qty);
        }
        if (qty > remainingQty()) {
            throw new IllegalArgumentException(
                    "fill qty " + qty + " exceeds remaining " + remainingQty() + " for order " + orderId);
        }
        filledQty += qty;
        status = (filledQty == quantity) ? OrderStatus.FILLED : OrderStatus.PARTIALLY_FILLED;
    }

    public long remainingQty() {
        return quantity - filledQty;
    }

    public boolean isFilled() {
        return status == OrderStatus.FILLED;
    }

    /** True while the order can still trade: NEW or PARTIALLY_FILLED. */
    public boolean isOpen() {
        return status == OrderStatus.NEW || status == OrderStatus.PARTIALLY_FILLED;
    }

    public long orderId() { return orderId; }
    public long userId() { return userId; }
    public String symbol() { return symbol; }
    public Side side() { return side; }
    public OrderType type() { return type; }
    public TimeInForce timeInForce() { return timeInForce; }
    public long price() { return price; }
    public long quantity() { return quantity; }
    public long sequence() { return sequence; }
    public long filledQty() { return filledQty; }
    public OrderStatus status() { return status; }

    @Override
    public String toString() {
        return "Order{id=" + orderId + ", user=" + userId + ", " + symbol + " " + side + " " + type
                + " " + timeInForce + ", price=" + price + ", qty=" + quantity
                + ", filled=" + filledQty + ", status=" + status + ", seq=" + sequence + "}";
    }
}

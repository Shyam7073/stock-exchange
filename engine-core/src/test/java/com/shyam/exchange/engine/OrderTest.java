package com.shyam.exchange.engine;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderTest {

    // ₹100.00 = 10_000 paise
    private static Order limitBuy(long qty) {
        return new Order(1L, 42L, "INFY", Side.BUY, OrderType.LIMIT, TimeInForce.GTC, 10_000L, qty, 1L);
    }

    @Test
    void newOrderStartsOpenAndUnfilled() {
        Order order = limitBuy(100);

        assertEquals(OrderStatus.NEW, order.status());
        assertEquals(0, order.filledQty());
        assertEquals(100, order.remainingQty());
        assertTrue(order.isOpen());
        assertFalse(order.isFilled());
    }

    @Test
    void partialFillUpdatesQuantitiesAndStatus() {
        Order order = limitBuy(100);

        order.fill(30);

        assertEquals(30, order.filledQty());
        assertEquals(70, order.remainingQty());
        assertEquals(OrderStatus.PARTIALLY_FILLED, order.status());
        assertTrue(order.isOpen());
    }

    @Test
    void severalFillsAddUpToFullFill() {
        Order order = limitBuy(100);

        order.fill(30);
        order.fill(70);

        assertEquals(0, order.remainingQty());
        assertEquals(OrderStatus.FILLED, order.status());
        assertTrue(order.isFilled());
        assertFalse(order.isOpen());
    }

    @Test
    void overfillIsRejectedAndLeavesOrderUnchanged() {
        Order order = limitBuy(100);
        order.fill(60);

        assertThrows(IllegalArgumentException.class, () -> order.fill(41));
        assertEquals(60, order.filledQty());
        assertEquals(OrderStatus.PARTIALLY_FILLED, order.status());
    }

    @Test
    void zeroOrNegativeFillIsRejected() {
        Order order = limitBuy(100);

        assertThrows(IllegalArgumentException.class, () -> order.fill(0));
        assertThrows(IllegalArgumentException.class, () -> order.fill(-5));
    }

    @Test
    void fillingAFilledOrderIsRejected() {
        Order order = limitBuy(100);
        order.fill(100);

        assertThrows(IllegalStateException.class, () -> order.fill(1));
    }

    @Test
    void zeroOrNegativeQuantityIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> limitBuy(0));
        assertThrows(IllegalArgumentException.class, () -> limitBuy(-1));
    }

    @Test
    void limitOrderNeedsPositivePrice() {
        assertThrows(IllegalArgumentException.class, () ->
                new Order(1L, 42L, "INFY", Side.SELL, OrderType.LIMIT, TimeInForce.GTC, 0L, 10L, 1L));
    }

    @Test
    void marketOrderMustHaveZeroPrice() {
        Order market = new Order(1L, 42L, "INFY", Side.BUY, OrderType.MARKET, TimeInForce.IOC, 0L, 10L, 1L);
        assertEquals(0, market.price());

        assertThrows(IllegalArgumentException.class, () ->
                new Order(2L, 42L, "INFY", Side.BUY, OrderType.MARKET, TimeInForce.IOC, 10_000L, 10L, 2L));
    }

    @Test
    void nullSymbolIsRejected() {
        assertThrows(NullPointerException.class, () ->
                new Order(1L, 42L, null, Side.BUY, OrderType.LIMIT, TimeInForce.GTC, 10_000L, 10L, 1L));
    }
}

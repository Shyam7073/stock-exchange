package com.shyam.exchange.engine;

public enum OrderType {
    /** Trades only at the given price or better. */
    LIMIT,
    /** Trades at whatever prices are in the book. Has no price of its own. */
    MARKET
}

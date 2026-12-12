package com.shyam.exchange.engine;

public enum TimeInForce {
    /** Good till cancelled: any unfilled remainder rests in the book. */
    GTC,
    /** Immediate or cancel: any unfilled remainder is cancelled straight away. */
    IOC
}

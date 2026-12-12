# Stock Exchange

A stock exchange backend in Java 21. Users deposit virtual cash and place buy and sell
orders on a fixed list of stocks. A matching engine matches orders by price-time priority,
trades settle into a double-entry ledger, and live market data streams to clients over
WebSockets.

> Status: **Phase 0 (setup).** The project builds, but there is no application code yet.
> See [`docs/BUILD_REFERENCE.md`](docs/BUILD_REFERENCE.md) for the full spec and roadmap.

## Modules

| Module | Purpose |
| --- | --- |
| `engine-core` | Order book and matching engine in plain Java (no Spring, no I/O) |
| `common` | Shared commands, events and DTOs |
| `gateway-service` | REST API: auth, validation, risk checks, holds |
| `engine-service` | Runs the matching engine and connects it to Kafka |
| `settlement-service` | Applies trades to the ledger, balances and holdings |
| `marketdata-service` | Last price, order book and candles over WebSockets |

## Requirements

- JDK 21
- Maven 3.9+
- Docker (needed from Phase 3 onward)

## Build

```bash
mvn clean install
```

## Ground rules

- Prices and money are `long` values in paise. Never `double` or `float`.
- Every order carries a `clientOrderId`, so retrying a request never creates a duplicate order.
- Every event carries a unique `eventId`, so consumers can skip duplicates.

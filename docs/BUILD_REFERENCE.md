# Stock Exchange Project: Build Reference

Dec 7, 2026 · @Noob\_Coder

## 1. Scope and goals

**What you are building:** a stock exchange backend. Users deposit virtual cash and place buy and sell orders on a fixed list of stocks. A matching engine matches orders by price-time priority, trades settle into a double-entry ledger, and live market data streams to clients over WebSockets.

**Goals**

- Correctness first: money and shares are never created or lost
- Low, measured latency (engine in microseconds, end to end in milliseconds)
- Crash recovery with zero lost orders
- Horizontal scaling by splitting stocks across engines
- Every claim backed by a test or a benchmark

**Not in scope (v1):** real money, KYC or brokers, futures and options, margin or short selling, a polished frontend (a minimal test page is enough).

**Levels**

| Level | Focus | Rough time |
| --- | --- | --- |
| 1. Solid core | Engine, gateway, Kafka flow, ledger, market data, Docker, CI, load tests | \~2 months |
| 2. Reliability and scale | Snapshots and recovery, multiple engines, gRPC, hot standby failover, Kubernetes, tracing, chaos tests | +1-2 months |
| 3. Senior depth | LMAX Disruptor, allocation-free hot path, GC tuning, Raft, Terraform, more order types | Ongoing |

**Ground rules (decide once, never break)**

- Store prices and money as `long` integers in paise. Never use `double` or `float` for money.
- Quantities are `long` share counts.
- The engine is the single source of truth for order sequence and trade timestamps (UTC).
- Every order request carries a `clientOrderId` so retries never create duplicate orders.
- Every event carries a unique `eventId` so consumers can deduplicate.

## 2. Architecture and order flow

**Services**

| Service | Responsibility | Tech | Owns |
| --- | --- | --- | --- |
| Gateway / order service | JWT auth, rate limiting, validation, risk check and money holds, sends orders to the engine | Spring Boot, Spring Security, Redis | `orders`, holds on `accounts` and `holdings` |
| Matching engine | One in-memory order book per stock, single-threaded matching, emits events | Plain Java core, thin Spring/gRPC wrapper | Command log in Kafka, snapshots |
| Settlement service | Consumes trade events, moves cash and shares through the ledger, releases leftover holds, updates order status | Spring Boot, Spring Data JPA | `ledger_entries`, `accounts`, `holdings`, `trades` |
| Market data service | Keeps last price, top of book and candles; pushes updates to clients | Spring Boot WebSocket, Redis pub/sub | Redis keys |
| Infrastructure | Storage, messaging, load balancing, monitoring | PostgreSQL, Kafka, Redis, Nginx, Prometheus, Grafana | - |

**Placing an order, step by step**

1. Client sends `POST /api/v1/orders` with a `clientOrderId`.
2. Gateway checks the JWT, applies the rate limit (Redis token bucket) and validates tick size, lot size and price band.
3. Risk check in one database transaction: lock the account row (`SELECT ... FOR UPDATE`); for a buy, check `cash_available >= price x qty`; for a sell, check `qty_available >= qty`. Move the amount from available to held, insert the order as `PENDING_NEW`, and insert an outbox row.
4. The outbox relay publishes the order command to Kafka topic `orders.commands`, keyed by symbol.
5. The engine for that symbol consumes commands in order, assigns a sequence number, matches, and publishes events to `engine.events` (keyed by symbol).
6. Settlement consumes events idempotently: for each trade, debit the buyer's held cash, credit the seller's cash, move shares; on fill or cancel, release any leftover hold; update order status.
7. Market data consumes the same events, updates Redis and broadcasts to WebSocket subscribers.
8. The client gets order updates on its private WebSocket channel.

**Cancelling an order:** gateway checks ownership, publishes a cancel command to the same topic and key (so it stays in order with that stock's other commands), the engine removes the remaining quantity and emits `OrderCancelled`, and settlement releases the hold.

## 3. Trading rules

**Instruments:** a fixed list (start with about 10 stocks). Each has a symbol, tick size (5 paise = ₹0.05), lot size (1 share), a reference price, and a price band (for example ±20% of the reference price).

**Order fields:** `orderId`, `clientOrderId`, `userId`, `symbol`, `side` (BUY or SELL), `type` (LIMIT or MARKET), `price` (limit orders only), `quantity`, `filledQty`, `timeInForce` (GTC or IOC), `status`, `sequence`, timestamps.

**Order statuses**

- `PENDING_NEW` → `NEW` → `PARTIALLY_FILLED` → `FILLED`
- `NEW` or `PARTIALLY_FILLED` → `CANCELLED`
- `PENDING_NEW` → `REJECTED` (failed validation or risk check)

**Matching rules**

- Price priority: the best bid is the highest buy price, the best ask is the lowest sell price.
- Time priority: within one price level, orders are matched first in, first out (by sequence number).
- A trade happens whenever best bid ≥ best ask. The trade price is the price of the order that was already resting in the book (the maker).
- An incoming order keeps matching until it is fully filled or nothing crosses. The remainder rests in the book (LIMIT + GTC) or is cancelled (IOC and MARKET orders).
- Market buy orders: hold cash at the top of the price band × quantity, then release whatever is not used.
- Self-trade prevention: if an incoming order would match the same user's resting order, cancel one of them. Pick a policy and record it as an ADR.
- Cancels only affect the remaining quantity and are idempotent (cancelling twice is not an error).

**Validation (reject before the order reaches the engine)**

- Quantity > 0 and a multiple of the lot size
- Price is a multiple of the tick size and inside the price band
- Symbol exists and trading is not halted
- User is under the open-orders limit
- Enough available cash (buy) or shares (sell)

## 4. Matching engine design

**Data structures (one order book per stock)**

- `bids`: `TreeMap<Long, PriceLevel>` sorted highest price first (reverse order)
- `asks`: `TreeMap<Long, PriceLevel>` sorted lowest price first
- `PriceLevel`: price, total quantity, and a FIFO queue of orders. A doubly linked list lets you remove a cancelled order in O(1).
- `orderIndex`: `HashMap<Long, Order>` from order ID to the order (and its list node), for O(1) cancel lookups

**Costs:** adding an order at a new price O(log P), where P = number of price levels; each fill O(1); cancel O(1), plus O(log P) if its price level becomes empty.

**Threading**

- Exactly one thread owns each order book. No locks inside the book: the single thread is what makes it safe and fast.
- Commands arrive through an input queue (Level 1: `BlockingQueue` or the Kafka consumer thread; Level 3: LMAX Disruptor).
- Scale out by giving each engine instance a group of stocks.

**Determinism:** the engine is a pure state machine. The same sequence of commands must always produce the same events. No `System.currentTimeMillis()`, randomness or database calls inside matching; timestamps are assigned when a command is sequenced. This is what makes replay-based recovery work.

**Commands in:** `NewOrder`, `CancelOrder`.

**Events out:** `OrderAccepted`, `OrderRejected`, `TradeExecuted` (tradeId, buyOrderId, sellOrderId, price, qty, maker side), `OrderPartiallyFilled`, `OrderFilled`, `OrderCancelled`, `BookUpdated` (top N levels).

**Code layout:** keep the engine in its own `engine-core` module with no Spring dependency: `OrderBook`, `PriceLevel`, `Order`, `MatchingEngine`, command and event classes. Test and benchmark it on its own (JUnit, jqwik, JMH).

**Snapshots (Level 2):** every N commands, serialize all books plus the last sequence number. Recovery = load the latest snapshot, then replay commands after that sequence.

## 5. Database schema (PostgreSQL)

| Table | Key columns | Notes |
| --- | --- | --- |
| `users` | id, email (unique), password\_hash, role, created\_at | Roles: TRADER, ADMIN |
| `accounts` | user\_id (PK), cash\_available, cash\_held, version | `CHECK (cash_available >= 0 AND cash_held >= 0)` |
| `holdings` | user\_id, symbol, qty\_available, qty\_held | PK (user\_id, symbol); same non-negative checks |
| `instruments` | symbol (PK), tick\_size, lot\_size, ref\_price, band\_pct, active | Config for validation |
| `orders` | order\_id (PK), client\_order\_id, user\_id, symbol, side, type, tif, price, qty, filled\_qty, status, created\_at, updated\_at | `UNIQUE (user_id, client_order_id)`; index (user\_id, created\_at DESC); index (symbol, status) |
| `trades` | trade\_id (PK), symbol, buy\_order\_id, sell\_order\_id, price, qty, engine\_seq, executed\_at | Index (symbol, executed\_at) |
| `ledger_entries` | id, txn\_id, asset (CASH or a symbol), user\_id, amount (signed), ref\_type, ref\_id, created\_at | Entries in one txn\_id sum to zero per asset |
| `outbox` | id, topic, msg\_key, payload (jsonb), created\_at, published\_at | Relay publishes rows where published\_at is null |
| `processed_events` | consumer, event\_id | PK (consumer, event\_id); for idempotent consumers |

**Rules**

- All money columns are `bigint` paise.
- A balance only changes together with its ledger entries, in the same transaction.
- Protect account rows with `SELECT ... FOR UPDATE` or optimistic locking on `version`. Try both and benchmark them.
- Manage schema changes with Flyway migrations from day one.

## 6. APIs, events and Kafka

**REST (gateway, prefix `/api/v1`)**

- `POST /auth/register`, `POST /auth/login` (JWT access token + refresh token)
- `POST /funds/deposit` (virtual cash), `GET /portfolio`
- `POST /orders`, `DELETE /orders/{id}`, `GET /orders/{id}`, `GET /orders?status=&cursor=` (cursor pagination)
- `GET /trades?symbol=&cursor=` (your own trades)
- `GET /market/{symbol}/book?depth=10`, `GET /market/{symbol}/candles?interval=1m`
- Admin only: `POST /admin/instruments`, `POST /admin/instruments/{symbol}/halt`

**Error format:** always `{ "code", "message", "traceId" }`. Status codes: 400 validation, 401/403 auth, 404 not found, 409 duplicate `clientOrderId`, 422 insufficient funds or shares, 429 rate limited.

**WebSocket channels**

- `/topic/market/{symbol}/trades`: public trade feed
- `/topic/market/{symbol}/book`: top-of-book updates
- `/user/queue/orders`: private order status updates

**gRPC (Level 2):** `MatchingEngine` service with `SubmitOrder`, `CancelOrder`, `GetBookSnapshot`, used between gateway and engine.

**Kafka topics**

| Topic | Key | Producer → consumers |
| --- | --- | --- |
| `orders.commands` | symbol | Gateway outbox → matching engine |
| `engine.events` | symbol | Matching engine → settlement, market data |
| `settlement.dlq` | symbol | Settlement → manual inspection and replay |

**Event rules**

- Keying by symbol keeps every stock's messages in order within one partition.
- Every event has `eventId`, `type`, `symbol`, `seq`, `timestamp`, `schemaVersion`, `payload`.
- Consumers record `eventId` in `processed_events` in the same transaction as their changes, so redelivered events are skipped.
- On failure: retry with exponential backoff, then send to the DLQ.

## 7. Reliability, testing and benchmarks

**Reliability**

- Commands are written to the log (Kafka) before the engine applies them, so the log is the source of truth.
- Recovery = latest snapshot + replay of later commands. Measure how long it takes.
- Outbox pattern for every database-to-Kafka message; idempotent consumers everywhere.
- Reconciliation job: total cash and shares match the ledger; held amounts match open orders.
- Level 2: a hot standby engine follows the same command log and takes over when the leader fails.

**Invariants (must always hold)**

- Total cash and total shares never change from trading; they only move between users.
- No balance or holding is ever negative.
- After matching, the book is never crossed (best bid < best ask).
- `filledQty ≤ quantity` for every order; no order is lost.

**Tests**

- Unit tests: full fill, partial fill, several fills across price levels, FIFO at one price, cancel of a partly filled order, IOC remainder, market order with an empty book, self-trade prevention.
- Property-based tests (jqwik): thousands of random command sequences, checking the invariants after each.
- Integration tests with Testcontainers (real PostgreSQL, Kafka, Redis).
- Chaos tests: kill the engine or settlement under load, add latency with Toxiproxy, then run reconciliation.

**Benchmarks**

- Engine only: JMH, reporting orders/sec and per-order latency.
- End to end: Gatling or k6 trader bots at a constant arrival rate (open model, to avoid coordinated omission).
- Record latency with HdrHistogram and report p50, p95, p99 and p99.9.
- Warm up before measuring; run the load generator on a separate machine; write down the hardware.

**Observability**

- Micrometer metrics: orders/sec, match latency, Kafka consumer lag, error rate, GC pauses; Prometheus + Grafana dashboards.
- Structured JSON logs that include a `traceId`.
- Level 2: OpenTelemetry tracing across all services, plus alerts.

## 8. Build roadmap and decision records

**Phases and "done" criteria**

1. **Engine core (plain Java):** limit and market orders, GTC and IOC, cancel, events. Done when 50+ unit tests and the property-based tests pass and you have a first JMH result.
2. **Spring Boot gateway + PostgreSQL:** register/login, deposit, place order with holds, Flyway. Done when an order works end to end with the engine embedded in the same app.
3. **Event-driven split:** outbox → Kafka → engine service → events → settlement, with idempotency and DLQ. Done when the invariants hold after 100k random orders.
4. **Market data + WebSockets:** Redis, trade and book streams. Done when 1,000 WebSocket clients receive live updates.
5. **Production basics:** docker-compose, GitHub Actions CI, AWS deployment, Prometheus and Grafana, load tests, README with results. **Level 1 complete: add it to your CV.**
6. **Level 2:** snapshots and recovery, several engines by symbol, gRPC, hot standby failover, Kubernetes, OpenTelemetry, chaos tests.
7. **Level 3:** Disruptor, allocation-free hot path, GC tuning, Raft, Terraform, stop-loss orders, opening auction.

**Repository layout (Maven multi-module)**

- `engine-core`: pure Java order book and matching
- `common`: events, commands, DTOs
- `gateway-service`, `engine-service`, `settlement-service`, `marketdata-service`
- `load-tests`: Gatling or k6 scripts and trader bots
- `infra`: Docker, docker-compose, later Kubernetes and Terraform
- `adr`: decision records; `docs/results`: benchmark reports

**Decision records to write (one short note each)**

- ADR-001: money stored as `long` paise
- ADR-002: single-threaded engine per stock
- ADR-003: Kafka topics keyed by symbol
- ADR-004: transactional outbox pattern
- ADR-005: trade price = maker's price
- ADR-006: self-trade prevention policy
- ADR-007: holds for market orders
- ADR-008: snapshot frequency and recovery approach

**Keep a build log:** note every bug, surprise and fix as you go. These become your interview stories.

## 9. Phase-wise development plan (simple version)

Each phase ends with something that works. Don't start the next phase until the current one meets its "done when" check. Times assume you're learning Java and Spring Boot alongside.

### Phase 0: Setup (2-3 days)

**Goal:** an empty project that builds.

1. Install JDK 21, IntelliJ IDEA, Docker and Git.
2. Create a GitHub repo with a Maven multi-module structure (`engine-core`, `common`, and the service modules, empty for now).
3. Add a basic README and `../.gitignore`.

**Done when:** `mvn clean install` succeeds and the repo is on GitHub.

### Phase 1: Order book in plain Java (2 weeks)

**Goal:** a working matching engine with no Spring, no database, no network.

1. Create `Order`, `Side`, `OrderType`, `OrderStatus` classes and enums.
2. Build `PriceLevel` (a FIFO queue of orders at one price).
3. Build `OrderBook` with bids and asks; first just add orders without matching.
4. Add matching for limit orders (best price first, then oldest first).
5. Handle partial fills and fills across several price levels.
6. Add cancel.
7. Add market orders and IOC.
8. Make the engine return events (`TradeExecuted`, `OrderFilled`, ...) instead of printing.
9. Write unit tests for every scenario in section 7.

**Done when:** all tests pass and a small console demo shows orders matching correctly.

### Phase 2: Prove the engine (3-4 days)

**Goal:** confidence that the engine is correct and fast.

1. Add property-based tests (jqwik) with random orders and check the invariants.
2. Add a JMH benchmark for orders per second and latency.

**Done when:** invariants hold over thousands of random runs and you have your first performance numbers.

### Phase 3: Spring Boot app with a database (2-3 weeks)

**Goal:** real users can trade through an API, all in one application.

1. Create the Spring Boot gateway app; run PostgreSQL with docker-compose; add Flyway.
2. Register and login with JWT; add roles.
3. Deposit virtual cash; view portfolio.
4. Place an order: validation, risk check, money or share hold, save the order.
5. Call the engine directly inside the same app (embedded).
6. Settle trades in the same app: update balances, holdings and ledger entries.
7. Cancel orders and release holds.
8. Add global error handling and cursor pagination.

**Done when:** in Postman, two users can place matching orders and their balances and shares are correct afterwards.

### Phase 4: Split into services with Kafka (2-3 weeks)

**Goal:** an event-driven system where each service has one job.

1. Add Kafka to docker-compose.
2. Add the outbox table and a relay that publishes order commands.
3. Move the engine into `engine-service`, consuming `orders.commands` and publishing `engine.events`.
4. Move settlement into `settlement-service`, consuming `engine.events`.
5. Make consumers idempotent (`processed_events` table).
6. Add retries with backoff and a dead-letter topic.
7. Write integration tests with Testcontainers.
8. Write a reconciliation script that checks the totals.

**Done when:** after 100k random orders, reconciliation passes with zero mismatches.

### Phase 5: Live market data (1-2 weeks)

**Goal:** prices and order updates appear live.

1. Create `marketdata-service` consuming `engine.events`.
2. Store last price and top of book in Redis.
3. Add WebSocket channels for trades, the order book and private order updates.
4. Make a very simple HTML page that shows the live feed.
5. Add Redis rate limiting at the gateway.

**Done when:** you open two browser windows, trade in one, and see updates instantly in both.

### Phase 6: Production-ready (2 weeks)

**Goal:** anyone can run it, and you have real numbers.

1. Dockerize every service; one `docker compose up` starts everything.
2. GitHub Actions CI: build and run tests on every push.
3. Add Prometheus metrics and a Grafana dashboard.
4. Write Gatling or k6 trader bots and run load tests.
5. Deploy to AWS.
6. Write the README: architecture diagram, how to run, benchmark results, and links to your ADRs.

**Done when:** the system runs in the cloud, the README shows real numbers, and **Level 1 is complete: put it on your CV.**

### After Level 1 (Level 2 phases)

- **Phase 7, crash recovery:** snapshots plus replay; kill the engine under load and prove zero lost orders.
- **Phase 8, scale out:** several engines by symbol, gRPC from gateway to engine, a hot standby with failover.
- **Phase 9, operations:** Kubernetes, OpenTelemetry tracing, alerts, chaos tests.

**Rough total for Level 1:** about 2.5-3 months alongside learning Java and Spring Boot. It gets faster from Phase 3 onward, once the basics are in place.

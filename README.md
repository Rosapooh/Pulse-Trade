# Pulse Trade

Real-time crypto trading at live market prices, powered by a price-time priority order matching engine.

Spring Boot REST/WebSocket backend, React trading UI, live index prices from Coinbase and a built-in market maker.

## Tech stack
| Layer     | Tech                                              |
|-----------|---------------------------------------------------|
| Engine    | Java 21, plain Java (no framework), in-memory     |
| API       | Spring Boot 3.5, REST + WebSocket (STOMP)         |
| Storage   | JDBC + Flyway; H2 file (dev), PostgreSQL 16 (prod) |
| Frontend  | React 18, TypeScript, Vite, STOMP (@stomp/stompjs) |

## Project layout
```
order-matching-engine/
├── pom.xml                 # Maven parent (multi-module)
├── backend/                # Spring Boot app + matching engine
├── frontend/               # React + Vite UI
├── docs/                   # requirements, architecture, order lifecycle
├── docker-compose.yml      # PostgreSQL for the prod profile
└── .env.example
```

## Prerequisites
- JDK 21+
- Maven 3.9+
- Node.js 20+
- Docker (optional, only for PostgreSQL / prod profile)

## Running locally (dev profile, no Docker needed)

**Backend** (http://localhost:8080):
```bash
mvn -pl backend spring-boot:run
```
Health check: http://localhost:8080/actuator/health
Dev users: `alice` / `alice123`, `bob` / `bob123` (dev profile only)
Dev data lives in an H2 file database at `backend/data/` and survives restarts; delete that folder to start fresh.

**Frontend** (http://localhost:5173):
```bash
cd frontend
npm install
npm run dev            # proxies /api and /ws to http://localhost:8080
# OME_BACKEND=http://localhost:18080 npm run dev   ← point the proxy at another backend
```
The trading screen shows the live order book (click a price to use it), recent trades, and,
after signing in, order entry and your orders, all updated live over WebSocket.

## Running the full stack with Docker (production setup)
```bash
cp .env.example .env               # change every secret in it
docker compose up -d --build --wait
```
- http://localhost: the trading UI, served by nginx, which also proxies the API and WebSocket
- http://localhost:3000: Grafana dashboard
- http://localhost:9090: Prometheus

This runs PostgreSQL, the backend (prod profile), nginx, Prometheus and Grafana. Configuration,
metrics, alerts and the runbook are in [docs/operations.md](docs/operations.md).

## API

Errors use RFC 9457 `application/problem+json`. Prices and quantities are decimal **strings**.

| Method | Path | Auth | Description |
|--------|------|------|-------------|
| POST   | `/api/auth/token` | – | `{username, password}` → `{accessToken, tokenType, expiresIn}` |
| GET    | `/api/instruments[/{symbol}]` | – | Symbols, tick/lot sizes, status, risk limits |
| GET    | `/api/orderbook/{symbol}?depth=20` | – | L2 snapshot with `sequence` |
| GET    | `/api/trades/{symbol}?limit=50` | – | Recent trades, newest first |
| POST   | `/api/orders` | JWT | Place order → 201 `{order, trades}` |
| GET    | `/api/orders?status=OPEN\|ALL&symbol=&limit=100` | JWT | Your orders, newest first |
| GET    | `/api/orders/{id}` | JWT | One of your orders |
| DELETE | `/api/orders/{id}` | JWT | Cancel (409 if already closed) |

Status codes: 400 invalid request · 401 not authenticated · 404 not found (also for other users' orders)
· 409 not cancellable · 422 risk limit breached · 503 engine busy/unavailable (`Retry-After`).

```bash
TOKEN=$(curl -s localhost:8080/api/auth/token -H 'Content-Type: application/json' \
  -d '{"username":"alice","password":"alice123"}' | jq -r .accessToken)

curl -s localhost:8080/api/orders -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"symbol":"BTC-USD","side":"BUY","type":"LIMIT","price":"65000.25","quantity":"0.5"}'
```

### WebSocket (STOMP at `ws://localhost:8080/ws`)
Send `Authorization: Bearer <token>` in the CONNECT frame for private updates (optional otherwise).

| Destination | Auth | Payload |
|-------------|------|---------|
| `/topic/orderbook.{symbol}` | – | Book delta: changed levels only; `quantity "0"` = level removed |
| `/topic/trades.{symbol}` | – | One message per trade |
| `/user/queue/orders` | JWT | Your order's latest state after every change |

To keep a live book: subscribe to deltas → GET the snapshot → drop deltas with
`sequence <= snapshot.sequence` → apply the rest.

## Persistence & recovery

```
request → journal INSERT (write-ahead, synchronous) → engine → in-memory read models → response
                                                            └→ history writer (async, batched) → orders / trades tables
```

| Table | Role |
|-------|------|
| `command_journal` | **Source of truth.** Every command, written *before* the engine applies it. If the write fails, the command is rejected (HTTP 503) and nothing changes. |
| `orders`, `trades` | History, written off the engine thread. Idempotent, so recovery can rebuild them from the journal. |
| `book_snapshots` | Engine state every `ome.persistence.snapshot-interval` commands, so recovery replays only the journal tail. |

On startup, each symbol loads its latest snapshot, then replays the journal after it. Replay is
deterministic: timestamps come from the journal, and **trade ids are per symbol** (identify a
trade by `symbol` + `tradeId`). New orders get ids above anything in the journal.
Verified by killing the process (`taskkill /F`) mid-session: book, trades and order states came back exactly.

## Tests
```bash
mvn test               # all backend tests + coverage report (backend/target/site/jacoco/index.html)
mvn verify             # ...and fail if coverage drops below the gates
```
`PostgresIntegrationTest` runs against real PostgreSQL 16 via Testcontainers when Docker is
available, and is skipped otherwise. Every other test uses a private in-memory H2 database per Spring context.

```bash
cd frontend
npm test               # Vitest + React Testing Library (fake API and WebSocket)
npm run coverage       # ...with coverage thresholds
npm run typecheck
# Contract test: real client code against a running backend (skipped unless the URL is set)
OME_LIVE_URL=http://localhost:8080 npx vitest run src/test/live.contract.test.ts
```

| Layer | What protects it |
|-------|------------------|
| Engine | Unit tests, a randomized invariant test (5,000 orders per seed), a deterministic-replay test, ≥ 97% line / 95% branch coverage gate |
| Concurrency | Sequencer stress tests, plus `ConcurrentTradingIntegrationTest`: 16 HTTP traders at once, then a full audit (fills = trades, book = open orders, never crossed, one journal row per command) and a restart that must reproduce the state |
| Persistence | Repository tests on the real schema, restart and recovery tests, and a forced-kill crash test (manual, see Phase 6) |
| API / UI | MockMvc and WebSocket integration tests, component tests, a live contract test |
| Coverage gates | Backend ≥ 95% line / 88% branch; frontend ≥ 95% statements / 90% branches |

## Performance

The engine alone does **~3 M orders/s at 1.2 µs p99** per symbol (target: 50k/s, < 1 ms).
Full HTTP stack: ~3–4.7k req/s on one laptop (the load generator shares the CPU).
Details, caveats (H2 vs PostgreSQL durability) and how to reproduce: [docs/performance.md](docs/performance.md).

```bash
mvn -pl backend -Pbench                                              # JMH microbenchmarks
mvn -pl backend -Pload -Dload.args="http://localhost:8080 32 300"    # HTTP load test
```

## Roadmap
- [x] Phase 1: Project setup
- [x] Phase 2: Core matching engine
- [x] Phase 3: Sequencing & concurrency
- [x] Phase 4: Validation & domain
- [x] Phase 5: REST + WebSocket API
- [x] Phase 6: Persistence & recovery
- [x] Phase 7: Trading UI
- [x] Phase 8: Testing (integration, JMH)
- [x] Phase 9: DevOps & monitoring (Docker images, compose, nginx, CI, Prometheus + Grafana)

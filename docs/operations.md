# Operations

## Running the full stack

```bash
cp .env.example .env              # then change every secret in it
docker compose up -d --build --wait
```

| URL | What | Reachable from |
|-----|------|----------------|
| http://localhost | Trading UI, API (`/api`), WebSocket (`/ws`), `/actuator/health` | everywhere (nginx) |
| http://localhost:3000 | Grafana: "Pulse Trade" dashboard (user `admin`) | this machine only |
| http://localhost:9090 | Prometheus, alert status under *Alerts* | this machine only |
| http://localhost:8080 | Backend directly (debugging, load tests) | this machine only |

`docker compose down` stops everything and keeps the data. `docker compose down -v` also deletes
the database, metrics and dashboards.

### Configuration (`.env`)

| Variable | Required | Meaning |
|----------|:--------:|---------|
| `DB_PASSWORD` | ✅ | PostgreSQL password |
| `JWT_SECRET` | ✅ | HS256 signing key, ≥ 32 characters (`openssl rand -base64 48`) |
| `OME_USER_0_NAME` / `OME_USER_0_PASSWORD`, `_1_` | ✅ | Traders. Passwords are `{bcrypt}` hashes, single-quoted |
| `GRAFANA_ADMIN_PASSWORD` | ✅ | Grafana `admin` password |
| `HTTP_PORT` / `PUBLIC_URL` | | Published port and the matching browser origin (CORS + WebSocket) |

Compose refuses to start if a required variable is missing.

**Generating a bcrypt hash** for a new trader password, without Docker:
```bash
htpasswd -bnBC 10 "" 'the-password' | tr -d ':\n' | sed 's/^\$2y/\$2a/'
```
Store it as `'{bcrypt}<hash>'`, in single quotes.

### Shutdown and restarts

On `SIGTERM` (`docker compose stop`, a deploy) the backend stops accepting orders, **drains each
symbol's queue**, flushes the history writer, then exits. Compose allows 30 s (`stop_grace_period`).
Accepted orders are never lost: they're in the write-ahead journal before they reach the engine,
and startup replays the journal (see *Persistence & recovery* in the README).

## Monitoring

Backend metrics are at `/actuator/prometheus` (internal only; nginx returns 404 for it).

| Metric | Type | Meaning |
|--------|------|---------|
| `ome_engine_match_seconds{symbol,command}` | histogram | Time inside the matching engine per command |
| `ome_sequencer_journal_seconds{symbol,command}` | histogram | Write-ahead journal write per command |
| `ome_sequencer_listeners_seconds{symbol,command}` | timer | Read models + WebSocket publishing per command |
| `ome_sequencer_queue_size{symbol}` | gauge | Commands waiting for the engine thread |
| `ome_sequencer_commands_total{symbol}` | counter | Commands processed (= journal sequence) |
| `ome_sequencer_journal_failures_total{symbol}` | counter | Commands refused because the journal write failed |
| `ome_projection_lag` | gauge | History changes not yet written to `orders`/`trades` |
| `ome_orders_accepted_total{symbol,type}` | counter | Orders accepted by the engine |
| `ome_orders_cancelled_total{symbol,reason}` | counter | Cancels: user, unfilled IOC/market remainder, FOK kill |
| `ome_orders_rejected_total{symbol,reason}` | counter | Engine-level rejections (should stay ~0) |
| `ome_trades_total{symbol}` | counter | Trades |
| `ome_recovery_replayed_commands{symbol}` | gauge | Journal entries replayed at the last startup |
| `http_server_requests_seconds{uri,status,...}` | histogram | API latency and status codes (validation = 400, risk = 422) |

`/actuator/health` includes an `engine` component: DOWN if a symbol's sequencer stopped or the
history writer is at 90% of its queue. `/actuator/health/liveness` and `/readiness` are for
orchestrators. The container health check uses liveness.

## Alerts and runbook

Defined in `monitoring/prometheus/alerts.yml`. A test fails if an alert uses a metric that doesn't exist.

### backend-down
**`OmeBackendDown`**: Prometheus can't scrape the backend.
1. `docker compose ps`, then `docker compose logs --tail=200 backend`.
2. Startup is slow if recovery replays a long journal: look for `Recovery finished in … ms`.
   Snapshots (`ome.persistence.snapshot-interval`) bound this.
3. `JWT_SECRET` shorter than 32 characters or a missing variable stops startup with a clear message.

### journal-failures
**`OmeJournalWriteFailures`**: orders are refused (HTTP 503 "Storage unavailable") because the
journal INSERT failed. Clients may retry: nothing was applied.
1. Check PostgreSQL: `docker compose ps postgres`, `docker compose logs postgres`.
2. Check disk space on the database volume.
3. The engine recovers by itself once writes succeed again. No restart needed.

### backlog
**`OmeSequencerBacklog`**: commands are queuing for one symbol. At `ome.engine.queue-capacity`
(10,000) new orders get HTTP 503 with `Retry-After`.
1. Look at *Journal write* p99 in Grafana. A slow database is the usual cause (each command waits for its INSERT).
2. If matching time is high instead, check *JVM heap* and GC.
3. Throughput options: faster disk for PostgreSQL, journal group commit (see `docs/performance.md`).

### projection-lag
**`OmeProjectionLag`**: order/trade history (`GET /api/orders?status=ALL`, trade history) is
behind. Open orders and live data are unaffected, because they're served from memory.
1. Usually the database is slow or down; check *journal-failures* first.
2. The writer retries with backoff and catches up on its own. At 90% of its queue the engine
   health component turns DOWN, and when the queue is full the engine waits rather than lose history.
3. Rows lost in a crash are rebuilt from the journal at the next startup.

## CI

`.github/workflows/ci.yml` runs on every push and pull request:
1. **backend**: `mvn verify`: all tests (including PostgreSQL via Testcontainers) plus coverage gates.
2. **frontend**: type check, tests with coverage thresholds, production build.
3. **docker**: builds both images, starts the whole stack, waits for health checks, then:
   - runs smoke tests through nginx and checks metrics are *not* public;
   - runs the HTTP load test (fails on any 5xx or crossed book);
   - checks Prometheus scrapes the backend and loaded the alert rules;
   - restarts the backend and checks the order book survives.

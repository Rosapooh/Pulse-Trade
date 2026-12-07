# Performance

Measured on 2026-12-06: Windows 11, 16 logical cores, JDK 24 (HotSpot), H2 2.3.
These are single-machine numbers. Treat them as relative and as a regression baseline, not as
production capacity.

## Targets (from `requirements.md`)

| Target | Required | Measured (engine) | Result |
|--------|----------|-------------------|--------|
| Throughput per symbol | ≥ 50,000 orders/s | **~3,000,000 orders/s** (mixed flow) | ✅ ~60× headroom |
| Matching latency | < 1 ms p99 | **1.2 µs p99** (mixed flow) | ✅ ~800× headroom |

## 1. Matching engine (JMH, `MatchingEngineBenchmark`)

The core alone, single thread, with a resting book of 100 levels × 10 orders per side. Every
benchmark keeps the book size constant (checked by `BenchmarkSmokeTest`).

| Benchmark | Throughput | p50 | p99 | p99.9 |
|-----------|-----------:|----:|----:|------:|
| `mixedFlow`: 1 order (passive or crossing) + 1 cancel request | 3.04 M ops/s | 0.3 µs | 1.2 µs | 17.9 µs |
| `placeAndCancel`: passive order then cancel it | 4.55 M pairs/s | 0.2 µs | 0.6 µs | 7.5 µs |
| `aggressiveMatchAndReplenish`: 1 full fill + 1 new resting order | 3.78 M pairs/s | 0.3 µs | 0.6 µs | 11.1 µs |
| `sweepFiveLevels`: taker fills 50 orders over 5 levels, then rebuild | 87.8 k sweeps/s (≈ 4.4 M fills/s) | 9.1 µs | 24.8 µs | 125 µs |

The p99.9 tail (tens of µs) is mostly GC and JIT activity. The engine allocates an `Order` and
a few events per command; object pooling (Phase 10) would flatten it.

## 2. Sequencer and write-ahead journal (JMH, `SequencerBenchmark`)

One client submitting a place, waiting for it, then a cancel, waiting for that, as the API does.
This is a *latency-bound* measure (one request in flight); more concurrent clients get more throughput.

| Journal | Round trips/s (2 commands each) | p50 | p99 | p99.9 |
|---------|--------------------------------:|----:|----:|------:|
| none (thread handoff only) | 48.7 k | 19 µs | 48 µs | 189 µs |
| H2 in-memory | 35.2 k | 24 µs | 99 µs | 377 µs |
| H2 file (as in dev) | 28.2 k | 30 µs | 97 µs | 357 µs |

So the journal costs roughly 5 µs per command on H2, and the thread handoff about 10 µs. Both are tiny
next to HTTP.

> ⚠️ **H2 is not a durability benchmark.** H2 file commits are not fsync'd per transaction. On
> PostgreSQL with `synchronous_commit=on`, each journal INSERT waits for a WAL flush (typically
> 0.1–2 ms on SSD), which would cap one symbol at roughly 1–10k commands/s. The fix is **group
> commit**: journal a batch of queued commands in one transaction. The sequencer is the single
> writer per symbol, so this is a contained change. Re-measure on PostgreSQL once Docker is available.

## 3. Full stack over HTTP (`LoadTest`)

Packaged jar, H2 file database, JWT auth, ETH-USD. The load generator runs **on the same
machine**, competing for CPU. Each client places limit orders within ±0.5% of the last price
(so roughly half cross) and cancels 10% of its open orders.

| Clients | Requests | Throughput | place p50 / p99 | cancel p50 / p99 | 5xx | Book crossed |
|--------:|---------:|-----------:|----------------:|-----------------:|----:|:------------:|
| 32 | 14,161 | 3,036 req/s | 12.1 / 43.9 ms | 3.1 / 18.9 ms | 0 | no |
| 64 | 14,071 | 4,657 req/s | 14.5 / 54.7 ms | 5.9 / 30.8 ms | 0 | no |

(409 responses are cancels of orders that had already filled: expected.)

**Where the time goes.** By Little's law, 32 clients ÷ 3,036 req/s ≈ 10.5 ms per request,
but the engine thread needs only about 45 µs per order: it is at most about 15% busy. Throughput still
rises with more clients, so the server is not saturated; the per-request cost is HTTP, Spring
Security, JSON and the client itself, all sharing 16 cores. Next steps if HTTP throughput matters:
run the load generator on another machine, tune Tomcat threads and keep-alive, and profile (JFR)
before optimising anything. **The matching engine is not the bottleneck.**

## 4. Full Docker stack on PostgreSQL (measured 2026-12-06)

`docker compose` stack (nginx → backend → PostgreSQL 16) on Docker Desktop for Windows (WSL2),
load test through nginx with 16 clients:

| Requests | Throughput | place p50 / p99 | cancel p50 / p99 | 5xx | Book crossed |
|---------:|-----------:|----------------:|-----------------:|----:|:------------:|
| 2,402 | 334 req/s | 58 / 205 ms | 5.8 / 54 ms | 0 | no |

That's about 10× slower than the H2 run, which is what section 2 predicted. On PostgreSQL every journal
INSERT waits for a durable WAL flush before the order is matched, and that flush crosses the
WSL2 virtual disk. Correctness was unaffected: 0 errors, the book was never crossed, and a backend
restart restored the identical book (1,830 commands replayed in 343 ms).
**The fix is journal group commit** (Phase 10): one flush for every batch of queued commands
instead of one per command. Expect much better numbers on a Linux host with a local SSD.

## Reproducing

```bash
# Microbenchmarks (~3 min), results also in backend/target/jmh-result.json
mvn -pl backend -Pbench
mvn -pl backend -Pbench -Dbench.args=Sequencer      # a subset, by regex

# HTTP load test against a running server
mvn -pl backend spring-boot:run                       # terminal 1
mvn -pl backend -Pload -Dload.args="http://localhost:8080 32 300 ETH-USD"   # terminal 2
```
Run the load test twice: the first run warms up the JIT.

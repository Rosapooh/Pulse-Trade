<h1 align="center">Pulse Trade</h1>

<p align="center"><b>A simulated crypto exchange with a real matching engine and live prices</b></p>

<p align="center">
  <img src="https://img.shields.io/badge/Java%2021-E76F00?style=flat-square&logo=openjdk&logoColor=white" alt="Java 21">
  <img src="https://img.shields.io/badge/Spring%20Boot%203.5-6DB33F?style=flat-square&logo=springboot&logoColor=white" alt="Spring Boot 3.5">
  <img src="https://img.shields.io/badge/React%2018-20232A?style=flat-square&logo=react&logoColor=61DAFB" alt="React 18">
  <img src="https://img.shields.io/badge/TypeScript-3178C6?style=flat-square&logo=typescript&logoColor=white" alt="TypeScript">
  <img src="https://img.shields.io/badge/PostgreSQL%2016-4169E1?style=flat-square&logo=postgresql&logoColor=white" alt="PostgreSQL 16">
  <img src="https://img.shields.io/badge/Docker-2496ED?style=flat-square&logo=docker&logoColor=white" alt="Docker">
</p>

Pulse Trade is a simulated crypto exchange. Traders place buy and sell orders, a matching engine pairs
them by best price and then by time, and everyone sees the market update live. Prices follow Coinbase,
but all trading uses virtual money.

The project focuses on the hard parts of an exchange: matching orders correctly, handling many traders
at once, keeping exact balances, and recovering every accepted order after a crash.

## How it works

```mermaid
flowchart TD
    T([Trader places an order]) --> C{Valid, within limits<br>and enough funds?}
    C -- No --> X[Rejected with a reason]
    C -- Yes --> J[(Journal<br>saved first)]
    J --> M[Matching engine<br>one thread per market]
    M --> B[Balances]
    M --> H[(Order and trade history)]
    M --> L([Live update in every browser])
    P[Coinbase prices] --> K[Market maker]
    K -- places orders --> C
    classDef start fill:#1f4e79,stroke:#1f4e79,color:#ffffff
    classDef step fill:#e8f1fa,stroke:#4a86b8,color:#12304a
    classDef store fill:#fdf1dc,stroke:#d09a3a,color:#4a3208
    classDef good fill:#e3f4e8,stroke:#4a9d66,color:#12381f
    classDef bad fill:#fbe6e4,stroke:#c8645a,color:#4d1712
    class T,L start
    class M,K,P step
    class J,H,C store
    class B good
    class X bad
```

1. **Check.** Each order is validated, tested against risk limits, and its funds are reserved.
2. **Record.** The order is written to a journal in the database before anything else happens.
3. **Match.** The engine pairs it with the best available orders. What is left can wait in the order book.
4. **Update.** Balances, order history and every connected browser are updated.

## Key features

- **Order types:** limit and market orders, with good-till-cancelled, immediate-or-cancel and
  fill-or-kill options.
- **Nine markets:** BTC, ETH, SOL, XRP, DOGE, ADA, LTC, LINK and AVAX against USD.
- **Live trading screen:** order book, price and depth charts, recent trades, portfolio and open orders.
- **Built-in market maker:** keeps buy and sell orders around the live Coinbase price, so there is
  always someone to trade with.
- **Pulse Alerts:** notify the trader about price levels, sudden moves or busy markets.
- **Accounts:** sign up, or start with one click as a guest, and add virtual funds.
- **Risk checks:** limits on order size, order value and distance from the market price.

## Design

- **One thread per market.** Only one thread can change an order book, so matching needs no locks and
  always happens in a strict order.
- **Exact numbers.** The engine counts prices and quantities in whole units, never in decimals that round.
- **No double spending.** Funds are reserved before an order reaches the engine, even across markets.
- **Live updates without gaps.** Every update carries a sequence number, so the browser knows which ones
  its copy of the order book already includes.

## Persistence & recovery

```mermaid
flowchart LR
    R([Restart]) --> S[(Load the latest<br>snapshot)]
    S --> J[(Replay the journal<br>after it)]
    J --> B[Rebuild balances]
    B --> O([Open for trading])
    classDef start fill:#1f4e79,stroke:#1f4e79,color:#ffffff
    classDef step fill:#e8f1fa,stroke:#4a86b8,color:#12304a
    classDef store fill:#fdf1dc,stroke:#d09a3a,color:#4a3208
    classDef good fill:#e3f4e8,stroke:#4a9d66,color:#12381f
    classDef bad fill:#fbe6e4,stroke:#c8645a,color:#4d1712
    class R,O start
    class S,J store
    class B good
```

The journal is the source of truth. After a restart, the system loads the latest snapshot and replays
the journal from that point, which rebuilds the same order book, trades and balances.

## Performance

| Test | Result |
|---|---|
| Matching engine alone | About 3 million operations per second |
| Full application with the H2 development database | 3,000 to 4,700 requests per second |
| Full application with PostgreSQL in Docker | 334 requests per second |

With PostgreSQL, every order waits until it is safely on disk, which is the main limit.

## Specifications

| | |
|---|---|
| Engine | Java 21, in memory, no framework |
| Backend | Spring Boot 3.5, REST and WebSocket (STOMP) |
| Frontend | React 18, TypeScript, Vite |
| Database | PostgreSQL 16 in production, H2 in development |
| Security | JWT sign-in, bcrypt passwords, rate limits |
| Testing | Unit, integration, concurrency and crash-recovery tests with coverage limits |
| Monitoring | Prometheus and Grafana |
| Deployment | Docker, GitHub Actions, Render |

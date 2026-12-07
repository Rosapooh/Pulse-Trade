# Architecture

```
React UI ──REST──▶ Spring Controllers ──▶ Validator ──▶ OrderSequencer (1 thread / symbol)
   ▲                                                          │
   │                                                    MatchingEngine (pure Java)
   │                                                          │
   └──── WebSocket/STOMP ◀── EventPublisher ◀─────────────────┘
                                   │
                    Async persistence (JPA) + Event journal (recovery)
```

## Principles
1. **Pure core.** `com.ome.engine` has no Spring, no I/O, no locks. Input: commands. Output: events.
2. **Single writer per symbol.** All commands for a symbol go through one thread, which gives
   strict ordering and no race conditions without synchronization.
3. **Persistence off the hot path.** Engine events are persisted asynchronously.
4. **Event-sourced recovery.** Every input command is journaled; the book is rebuilt by replay.

## Packages (`com.ome`)
| Package       | Responsibility                                      | Phase |
|---------------|-----------------------------------------------------|-------|
| `config`      | Spring config, typed properties, CORS               | 1     |
| `engine`      | Order book, price levels, matching logic, events    | 2     |
| `sequencer`   | Per-symbol single-threaded command queues           | 3     |
| `domain`, `validation`, `exception` | Instruments, validation, risk  | 4     |
| `api`, `service`, `websocket`, `security` | REST, STOMP, JWT         | 5     |
| `persistence`, `recovery` | JPA entities/repos, journal, snapshots  | 6     |
| `monitoring`  | Micrometer metrics                                  | 9     |

## Data structures
- `OrderBook`: `TreeMap<Long, PriceLevel>` for bids (descending) and asks (ascending)
- `PriceLevel`: FIFO queue of orders at one price, plus total quantity
- `HashMap<Long, Order>` index for O(1) cancel lookup

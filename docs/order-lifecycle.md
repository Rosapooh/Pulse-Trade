# Order Lifecycle

```
              ┌──────────── validation fails ───────────▶ REJECTED
              │
  submit ──▶ NEW ──── partial match ───▶ PARTIALLY_FILLED ──── remaining filled ──▶ FILLED
              │                               │
              ├──── fully matched ────────────┼──────────────────────────────────▶ FILLED
              │                               │
              └──── cancel ───────────────────┴──── cancel ──────────────────────▶ CANCELLED
```

| Status             | Meaning                                                 | Terminal |
|--------------------|---------------------------------------------------------|----------|
| `NEW`              | Accepted, resting on the book, nothing filled yet       | No       |
| `PARTIALLY_FILLED` | Some quantity filled, remainder resting                 | No       |
| `FILLED`           | Entire quantity filled                                  | Yes      |
| `CANCELLED`        | Cancelled by user, or unfilled MARKET/IOC remainder     | Yes      |
| `REJECTED`         | Failed validation or risk checks; never reached the book| Yes      |

## Matching example
Book (asks): `100.00 × 5 (order A, t1)`, `100.00 × 3 (order B, t2)`, `101.00 × 10 (order C)`

Incoming: **BUY LIMIT 8 @ 100.50**
1. Match A: 5 @ 100.00 → A FILLED
2. Match B: 3 @ 100.00 → B FILLED, incoming fully filled → FILLED
3. C untouched (101.00 > 100.50)

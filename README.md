# Double-Entry Ledger

[![build](https://github.com/nupurad/double-entry-ledger/actions/workflows/build.yml/badge.svg)](https://github.com/nupurad/double-entry-ledger/actions/workflows/build.yml)

A payments ledger in Java 25 and Spring Boot 4. Money moves only through
balanced double-entry transactions, stays correct under heavy concurrency, and
every claim below is backed by a test or a benchmark you can re-run.

![The demo console: accounts with live balances, a posted transfer with its full JSON response, and panels for the Kafka-backed statement and the invariant check](docs/images/demo-console.png)

The service ships with a demo console at `http://localhost:8080` that makes the
backend visible: retry a transfer with the same Idempotency-Key and watch the
identical response come back with no money moving, watch a statement line
arrive a second later once its event has been through Kafka, and re-derive
every balance from the entries on demand.

## What it proves

| | |
| --- | --- |
| **Correct under load** | 115,150 transfers, zero errors, zero balance drift — every balance re-derived from 232,300 entries in **371 ms** |
| **Hot accounts solved, and measured** | With all traffic on one merchant: **19.5% errors to zero**, throughput 2.1x, median latency **7.2 s to 2 ms** |
| **Locking strategy chosen on evidence** | Three interchangeable strategies benchmarked; under contention p99 ranges from **129 ms to 1,472 ms** depending which one runs |
| **Events that can't be lost or doubled** | Transactional outbox to Kafka, at-least-once delivery, exactly-once effects |
| **Everything measured** | 15 benchmark runs in [`docs/benchmarks/results.csv`](docs/benchmarks/results.csv) |
| **Everything tested** | 54 tests against real Postgres, Redis and Kafka via Testcontainers |

Why each design decision was taken, what it was weighed against, and what the
measurements said: **[docs/design-decisions.md](docs/design-decisions.md)**.

## Architecture

```mermaid
flowchart LR
    client([Client])

    subgraph service["Ledger service"]
        direction TB
        api["Transfer API<br/>idempotency, validation"]
        poster["LedgerPoster<br/>the only way money moves"]
        relay["Outbox relay"]
        listener["Statement listener"]
        api --> poster
    end

    pg[("PostgreSQL<br/>accounts · entries · outbox<br/>idempotency_keys")]
    redis[("Redis<br/>replay cache")]
    kafka{"Kafka<br/>ledger.transfers"}
    grafana["Prometheus → Grafana"]

    client -->|"POST /v1/transfers"| api
    api -.->|"fast replay"| redis
    poster ==>|"one transaction:<br/>entries, balances, events"| pg
    relay -->|"poll SKIP LOCKED"| pg
    relay -->|"keyed by account"| kafka
    kafka --> listener
    listener -->|"dedupe, then project"| pg
    service -.->|"metrics"| grafana
```

Postgres is the only thing on the commit path. Redis just makes retries faster,
and Kafka is fed from the outbox *after* the commit — so a crash can never leave
a transfer half-done or an event without its transfer.

## Run it

Requirements: Java 25 and Docker Desktop.

```bash
./mvnw verify                 # build and run all tests (Testcontainers starts Postgres)
docker compose up -d          # Postgres :5433, Redis :6380, Kafka :9094, Prometheus :9090, Grafana :3000
./mvnw spring-boot:run        # start the API on http://localhost:8080
```

Then open **<http://localhost:8080>** for the demo console: press *Set up a demo
ledger* and you have four funded accounts to move money between. It is one
static page with no build step, and it exists to make the backend visible —
send a transfer, press *Send again with the same key* and watch the identical
response come back marked `REPLAYED` with no money moving; watch a statement
line appear a second later once the event has been through the outbox, Kafka
and the projection; run the invariant check and see every balance re-derived
from the entries.

### Try the API

```bash
# Open a platform cash account and two customer wallets
curl -s -X POST localhost:8080/v1/accounts -H 'Content-Type: application/json' \
  -d '{"name":"Platform cash","type":"ASSET","currency":"USD"}'
curl -s -X POST localhost:8080/v1/accounts -H 'Content-Type: application/json' \
  -d '{"name":"Alice wallet","type":"LIABILITY","currency":"USD"}'

# Top up Alice with $100.00 (10000 cents). Every transfer needs an Idempotency-Key.
curl -s -X POST localhost:8080/v1/transfers -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: topup-alice-001' \
  -d '{"fromAccountId":"<cash-id>","toAccountId":"<alice-id>","amountMinor":10000,"currency":"USD"}'

# Run the same command again: same response, header "Idempotent-Replayed: true",
# and Alice is still credited only once.

curl -s localhost:8080/v1/accounts/<alice-id>
```

## API

| Method | Path | Purpose |
| --- | --- | --- |
| `POST` | `/v1/accounts` | Open an account |
| `GET` | `/v1/accounts/{id}` | Account details and balance |
| `POST` | `/v1/accounts/{id}/shards` | Split a hot account's balance across N rows |
| `POST` | `/v1/transfers` | Move money: debit `fromAccountId`, credit `toAccountId`. Requires `Idempotency-Key` |
| `GET` | `/v1/transfers/{id}` | A transfer and its entries |
| `GET` | `/v1/accounts/{id}/statement` | Statement feed from the read model, newest first |
| `POST` | `/admin/invariants/check` | Re-derive every balance from the entries; 200 if the ledger holds, 409 if not |
| `GET` | `/actuator/health` | Health check |
| `GET` | `/actuator/prometheus` | Metrics for Prometheus |

Errors are [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem responses
with a machine-readable `code`: `INSUFFICIENT_FUNDS`, `CURRENCY_MISMATCH`,
`SAME_ACCOUNT`, `ACCOUNT_NOT_FOUND`, `TRANSACTION_NOT_FOUND`,
`VALIDATION_FAILED`, `MALFORMED_REQUEST`, `IDEMPOTENCY_KEY_REQUIRED`,
`INVALID_IDEMPOTENCY_KEY`, `IDEMPOTENCY_KEY_REUSED`, `ACCOUNT_ALREADY_SHARDED`, and `CONCURRENCY_CONFLICT`
(503 with `Retry-After`; safe to retry with the same key).

## How a transfer works

The whole design rests on one transaction boundary. The idempotency key, the
journal entries, the balance updates and the outbox event all commit together,
or none of them do.

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant A as Transfer API
    participant I as IdempotencyService
    participant L as LedgerPoster
    participant P as PostgreSQL
    participant R as Redis

    C->>A: POST /v1/transfers (Idempotency-Key)
    A->>I: execute(key, request)
    I->>R: seen this key before?
    R-->>I: miss
    rect rgb(237, 246, 255)
        Note over I,P: one database transaction
        I->>P: claim the key (unique index)
        Note over I,L: the transfer runs in a savepoint,<br/>so a 422 still stores its answer
        L->>P: transaction header + immutable entries
        L->>P: outbox event per account
        L->>P: balance updates, in account-id order
        I->>P: store the response for this key
    end
    I->>R: cache the response
    A-->>C: 201 Created
```

A retry with the same key never reaches the ledger at all: it is answered from
the stored response, byte for byte, with an `Idempotent-Replayed: true` header.

## What it guarantees

| Guarantee | How it is enforced |
| --- | --- |
| Every transaction balances (debits = credits) | Checked in `LedgerPoster`, and re-checked by a deferred Postgres trigger at `COMMIT` |
| Entries are never edited or deleted | Postgres trigger rejects `UPDATE` and `DELETE` on `entries` |
| No overdrafts, even under concurrency | The configured locking strategy (below), plus a `CHECK` constraint |
| No deadlocks between opposite transfers | Balance updates always run in ascending account-id order |
| Stored balance = sum of entries | Verified by the concurrency test after 200 simultaneous transfers |
| A retried transfer never moves money twice | Idempotency key claimed in the same database transaction as the transfer |
| A retry gets exactly the first response | Response stored per key (successes and 4xx errors) and replayed byte for byte |
| One busy account doesn't serialize everything | Its balance is split across N rows, so concurrent credits take different locks |
| The whole ledger still adds up | `POST /admin/invariants/check` re-derives every balance from the entries in one consistent snapshot |
| An event is never lost, and never announces a transfer that rolled back | The event is written to the outbox in the same transaction as the entries |
| A redelivered event has no second effect | The consumer claims the event id in the same transaction as its own write |

## Design decisions

The short version. Each of these is written up properly — alternatives
considered, and the measurement behind the choice — in
[docs/design-decisions.md](docs/design-decisions.md), along with the known
limitations.

- **Debit/credit entries with account types.** Each entry has a direction and a
  positive amount. Assets and expenses grow with debits; liabilities, equity and
  revenue grow with credits. Balances are stored on each account's normal side.
- **Money as `BIGINT` minor units** (cents). No floating point anywhere.
- **UUID identifiers**, generated in the application.
- **Plain SQL with `JdbcClient`**, not JPA, so the locking and batching are explicit.
- **Read Committed isolation.** Each strategy's row locks or version checks
  are enough; Serializable isn't needed.
- **Idempotency keys live in Postgres; Redis is only a cache.** The key is
  claimed inside the transfer's transaction and the transfer runs in a
  savepoint, so a business error (for example insufficient funds) rolls back
  the money movement but still stores the error for replay. Two requests with
  the same key at once: the second waits for the first, then replays its
  response. If Redis is down, requests fall back to Postgres.
- **Hot accounts are sharded, not special-cased.** A busy account's balance lives
  in N rows instead of one, so concurrent credits rarely collide. Debits try one
  shard and fall back to draining several, so a payment is never rejected for
  money the account holds. Everything else about the account is unchanged.
- **The entries are the only source of truth.** Stored balances are a cache, and
  the invariant checker exists to prove the cache never silently diverges.
- **Events go through an outbox, not a direct publish.** No transaction spans
  Postgres and Kafka, so a transfer writes its events to a table alongside the
  entries and a relay moves them afterwards. Delivery is at-least-once by
  design, and consumers deduplicate.
- **The event is a published contract, not the domain object.** `TransferPostedEvent`
  is defined separately from the ledger's own records, so the schema can change
  without breaking consumers.
- **Money only enters through transactions.** Accounts open at zero. A top-up is
  a transfer from a platform cash account (an asset) to a customer wallet (a liability).

## Concurrency strategies

The same correctness tests run against all three; pick one at startup with
`ledger.concurrency.strategy` (or `LEDGER_CONCURRENCY_STRATEGY`).

| Strategy | How a balance changes | Under contention |
| --- | --- | --- |
| `ATOMIC` (default) | One `UPDATE … SET balance = balance + :change WHERE balance + :change >= 0` per account | Short row lock per statement; no extra reads |
| `PESSIMISTIC` | `SELECT … FOR NO KEY UPDATE` locks the rows, Java checks funds, then `UPDATE` | Requests queue on the row lock |
| `OPTIMISTIC` | Read without locks, then `UPDATE … WHERE version = :read` | Lost races retry in a savepoint (5 attempts, jittered backoff), then `503 CONCURRENCY_CONFLICT` |

All three update accounts in one global order, so opposite transfers can't
deadlock. `PESSIMISTIC` uses `FOR NO KEY UPDATE` because `FOR UPDATE` conflicts
with the `KEY SHARE` lock that each new entry's foreign key takes on its account.

## Hot accounts

When most payments land on one merchant, every transfer queues on that single
row and adding servers doesn't help. The fix is to split the account's balance
across several rows:

```bash
# Open an account already sharded
curl -s -X POST localhost:8080/v1/accounts -H 'Content-Type: application/json' \
  -d '{"name":"Big merchant","type":"LIABILITY","currency":"USD","shardCount":16}'

# Or split an existing account that has become busy
curl -s -X POST localhost:8080/v1/accounts/<id>/shards -H 'Content-Type: application/json' \
  -d '{"shardCount":16}'
```

Nothing else changes: `GET /v1/accounts/{id}` still returns one balance (the sum
of the shards), and transfers in and out work exactly as before.

| Operation | On a sharded account |
| --- | --- |
| Credit | Goes to a shard chosen at random: concurrent credits take different row locks |
| Debit | Tries one random shard; if that shard is short, locks the shards in order and takes from as many as needed |
| Read | Sums the shard rows, so the balance is always exact |
| Overdraft | Still impossible: the drain path checks the total before taking anything |

Measure the difference:

```bash
./scripts/hot-account-benchmark.sh                                  # 500/s, 80% to the merchant
STRATEGY=PESSIMISTIC HOT_RATIO=1.0 TARGET_RPS=800 \
  ./scripts/hot-account-benchmark.sh                                # longer lock hold, all traffic on one account
```

### Results

Two runs, because the first one is the more useful lesson.

**At moderate load, sharding changed nothing.** ATOMIC strategy, 1,000 paying
wallets, 80% of transfers crediting one merchant, ramping to 500/s then holding
60 s:

| Merchant layout | Completed | Errors | p50 | p95 | p99 | Max |
| --- | --- | --- | --- | --- | --- | --- |
| 1 row | 37,650 | 0 | 2 | 3 | 52 | 693 |
| 16 shards | 37,650 | 0 | 2 | 4 | 58 | 453 |

About 335 writes/s landed on the merchant's row. Under ATOMIC that row is locked
for one statement plus the commit, on the order of a millisecond, so one row
absorbs far more than that. The row was never the bottleneck, and the small p99
difference is run-to-run noise.

**Once the row really is the bottleneck, sharding is the difference between
collapsing and working.** PESSIMISTIC strategy, which holds the row lock across
a round trip to the application, with 100% of transfers crediting the merchant,
ramping to 800/s then holding 60 s:

| Merchant layout | Completed | Errors | Throughput | p50 | p95 | p99 | Max |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 row | 48,417 | 11,733 (19.5%) | 323/s | 7,227 | 24,983 | 26,698 | 60,002 |
| 16 shards | 60,150 | **0** | **668/s** | **2** | **10** | **232** | 761 |

Same code, same load, one configuration value apart:

- **Errors: 19.5% → 0.** Unsharded, requests queued on the single row until the
  connection pool and then the server's accept queue overflowed.
- **Throughput: 2.1x** (323 → 668 successful transfers/s).
- **Median latency: 7.2 seconds → 2 milliseconds.** The p99 fell from 26.7 s to
  232 ms, and the worst request from a 60 s timeout to 761 ms.
- Unsharded, only 26% of requests finished under 800 ms. Sharded, **100%** did.

Both runs passed the invariant check afterwards (`"holds": true`, zero drift
across 122,300 entries), so the faster configuration is not trading correctness
for speed.

**The takeaway for the design:** sharding is not a free upgrade, it is a tool for
a specific problem. It costs an extra table, a one-way migration step, and a
more complicated debit path, and at moderate load it buys nothing. That is why
it is opt-in per account rather than the default — and why the lock strategy
matters so much: ATOMIC's short lock hold raises the load a single row can take
before any of this is needed.

## Proving the books add up

```bash
curl -s -X POST localhost:8080/admin/invariants/check | python3 -m json.tool
```

Returns `200` when the ledger holds and `409` when it does not, with the detail
either way. It checks four things:

1. Total debits equal total credits across every entry ever written.
2. Every individual transaction's debits equal its credits.
3. Every account's stored balance equals the sum of its entries (for a sharded
   account, the sum of its shards).
4. Every sharded account still has all of its shard rows.

The check runs in one `REPEATABLE READ` transaction, so it reads a single
consistent snapshot. Without that, a transfer committing between two of its
queries would look like drift. It takes no locks, so transfers keep running.

```bash
./scripts/invariant-run.sh            # ~1M transfers, then check the books
TRANSFERS=100000 ./scripts/invariant-run.sh
```

Measured on a MacBook Air M4 (16 GB), ATOMIC strategy, 1,000 wallets at 1,000
transfers/s:

| | |
| --- | --- |
| Transfers sent | 115,150 |
| Failed | 0 |
| Transactions checked | 116,150 |
| Entries checked | 232,300 |
| Total debits | 1,000,005,812,355 cents |
| Total credits | 1,000,005,812,355 cents |
| Accounts with drift | 0 |
| Check duration | 371 ms |

Every account's stored balance matched the sum of its entries, and the full
check over 232,300 entries took under half a second.

## Events and the read model

A transfer has to update the ledger *and* tell other services about it, and no
transaction spans Postgres and Kafka. Publishing before the commit would
announce transfers that later roll back; publishing after it loses events when
the process dies in between. So the ledger writes the event to an `outbox`
table in the same transaction as the entries, and a relay moves it to Kafka
afterwards.

```
POST /v1/transfers
      │
      ▼  one database transaction
 ┌──────────────────────────────────────────┐
 │ transactions + entries + balances        │
 │ outbox rows (one per account involved)   │
 └──────────────────────────────────────────┘
      │  committed
      ▼
 OutboxRelay  ── SELECT … FOR UPDATE SKIP LOCKED ──▶ Kafka (keyed by account)
      │  marks published_at after the broker acknowledges
      ▼
 StatementListener ──▶ StatementProjector ──▶ account_statement
                       (claims event_id in the same transaction)
```

- **Events are keyed by account**, so everything about one account lands on one
  partition and arrives in the order it was written. A transfer produces one
  event per account involved.
- **The relay waits for every broker acknowledgement** before marking a batch
  published. If anything fails, the transaction rolls back and the rows are
  retried on the next pass.
- **Delivery is at-least-once, never at-most-once.** If Kafka acknowledges a
  message and the commit then fails, the event is published again. That is why
  `processed_events` exists: the consumer claims the event id in the same
  transaction as its own write, so a duplicate has no second effect.
- **Published rows are kept**, not deleted, as a record of what was sent and
  when. The partial index means the relay only ever scans rows still waiting —
  on a table of 200,000 rows the index covering the unpublished ones is 16 kB.

The statement read model is what the events are for. It answers "what happened
on my account, and who was on the other side", which the ledger tables cannot
do without joining both legs of every transaction:

```bash
curl -s localhost:8080/v1/accounts/<id>/statement | python3 -m json.tool
```

In production this projection would belong to a separate service with its own
database; here it shares one so the whole thing runs with `docker compose up`.

## Benchmarks

```bash
./scripts/benchmark.sh                  # every strategy, 1000 wallets (low contention)
ACCOUNTS=10 ./scripts/benchmark.sh      # every strategy, 10 wallets (high contention)
```

Each strategy runs on a fresh database under the same open-model load (ramp
to `TARGET_RPS`, default 1000/s, over 30 s, hold 60 s). Gatling writes an HTML
report per run to `load-tests/target/gatling/`; watch live in Grafana at
http://localhost:3000.

### Results

MacBook Air M4 (16 GB), Java 26, Postgres 18 and Redis 8 in Docker, connection pool of 20.
Gatling ran on the same machine. Open-model load: ramp from 10 to the target rate over 30 s, then
hold it for 60 s. Latencies are end to end, in milliseconds, and include the ramp-up. Errors are
requests that didn't get a `201`.

**Contention below capacity: 10 wallets, 300 transfers/s.** The fairest comparison of the strategies.

| Strategy | Succeeded | Errors | p50 | p95 | p99 | Max |
| --- | --- | --- | --- | --- | --- | --- |
| ATOMIC | 22,650 | 0% | 2 | 10 | 129 | 520 |
| PESSIMISTIC | 22,650 | 0% | 2 | 17 | 513 | 1,147 |
| OPTIMISTIC | 21,965 | 3.0% (all `503`) | 2 | 867 | 1,472 | 2,726 |

**Low contention: 1,000 wallets, 1,000 transfers/s**

| Strategy | Succeeded | Errors | p50 | p95 | p99 | Max |
| --- | --- | --- | --- | --- | --- | --- |
| ATOMIC (run 1) | 75,150 | 0% | 2 | 20 | 551 | 1,267 |
| ATOMIC (run 2) | 75,150 | 0% | 2 | 59 | 754 | 1,737 |
| PESSIMISTIC | 75,150 | 0% | 2 | 18 | 77 | 240 |
| OPTIMISTIC | 75,150 | 0% | 2 | 8 | 55 | 308 |

**Overload: 10 wallets, 1,000 transfers/s**

| Strategy | Succeeded | Errors | p50 | p95 | p99 |
| --- | --- | --- | --- | --- | --- |
| ATOMIC | 46,907 | 37.6% | 9,147 | 29,089 | 30,093 |
| PESSIMISTIC | 67,101 | 10.7% | 1,463 | 16,804 | 17,110 |
| OPTIMISTIC | 31,630 | 57.9% | 2,657 | 29,119 | 30,879 |

### What the numbers show

- **Under real contention, ATOMIC wins.** At 300 transfers/s across 10 wallets it had zero errors
  and the best tail (p99 129 ms). Its row lock lasts one statement. PESSIMISTIC holds its locks
  across a round trip to Java, so its tail is about 4x worse (p99 513 ms). OPTIMISTIC loses version
  races, retries with backoff while holding a connection, and gave up on 3% of transfers (`503`,
  safe to retry); its p95 is close to a second.
- **At low contention the strategies are close.** All three handled 1,000 transfers/s with zero
  errors and a 2 ms median. ATOMIC showed a worse p99 in both runs (551 and 754 ms). ATOMIC also
  ran first in both runs, so this may be an ordering effect; re-running with the order reversed
  (`STRATEGIES="OPTIMISTIC PESSIMISTIC ATOMIC"`) would settle it.
- **Past capacity, every strategy collapses.** At 1,000 transfers/s on 10 wallets, thousands of
  requests queued for the 20 database connections and failed after the 30 s pool timeout (`500`),
  and the server's accept queue overflowed. OPTIMISTIC degraded worst (58% errors), since retries
  multiply the load exactly when the system is saturated. Overload numbers show how a system fails,
  not which strategy is faster.
- **Correctness held in every run:** no lost updates, overdrafts or deadlocks. Every failure was a
  timeout, a `503`, or a dropped connection, never a wrong balance.
- **The hot-account problem is real and measurable** (see the overload rows). Phase 4 addresses it
  with sharded sub-balances.

Every run, including the raw percentiles, is in
[`docs/benchmarks/results.csv`](docs/benchmarks/results.csv).

To reproduce:

```bash
ACCOUNTS=10 TARGET_RPS=300 ./scripts/benchmark.sh      # contention below capacity
./scripts/benchmark.sh                                 # low contention
ACCOUNTS=10 ./scripts/benchmark.sh                     # overload
```

## Project layout

```
src/main/java/com/nupurad/ledger
├── account/    accounts: API, service, repository
├── idempotency/ Idempotency-Key handling: Postgres record, Redis cache, replay
├── invariant/  the ledger-wide correctness check
├── outbox/     transactional outbox: events and the Kafka relay
├── statement/  the read model built from those events
├── ledger/     LedgerPoster (the only way money moves), entries, transactions
├── transfer/   transfer API on top of the ledger
└── common/     error handling
src/main/resources/db/migration   Flyway SQL migrations
src/main/resources/static          the demo console (one static page, no build step)
load-tests/                        Gatling load tests (standalone Maven project)
observability/                     Prometheus config and the Grafana dashboard
scripts/benchmark.sh               Benchmarks every strategy on a fresh database
scripts/hot-account-benchmark.sh   Measures hot-account sharding, before and after
scripts/invariant-run.sh           Large transfer run, then the invariant check
docs/design-decisions.md           Why each choice was made, and what it was weighed against
docs/benchmarks/                   Benchmark results (results.csv) and the exporter
.github/workflows/build.yml        CI: every test on every push and pull request
```

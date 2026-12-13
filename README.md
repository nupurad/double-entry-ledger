# Double-Entry Ledger

A payments ledger in Java 25 and Spring Boot 4: money moves only through
balanced double-entry transactions, stays correct under heavy concurrency, and
every claim is backed by a test or a benchmark.

> **Status: Phase 3.** A correct, concurrency-safe ledger core (Phase 1),
> idempotent transfers backed by Postgres and Redis (Phase 2), and three
> interchangeable locking strategies with load tests and live dashboards to
> compare them (Phase 3). Hot-account optimizations and Kafka come next.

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

## Design decisions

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

## Benchmarks

```bash
./scripts/benchmark.sh                  # every strategy, 1000 wallets (low contention)
ACCOUNTS=10 ./scripts/benchmark.sh      # every strategy, 10 wallets (high contention)
```

Each strategy runs on a fresh database under the same open-model load (ramp
to `TARGET_RPS`, default 1000/s, over 30 s, hold 60 s). Gatling writes an HTML
report per run to `load-tests/target/gatling/`; watch live in Grafana at
http://localhost:3000.

Results (fill in from your runs; machine: _e.g. MacBook Air M4, 16 GB_):

| Strategy | Wallets | Throughput (transfers/s) | p50 | p99 | Errors |
| --- | --- | --- | --- | --- | --- |
| ATOMIC | 1000 | | | | |
| PESSIMISTIC | 1000 | | | | |
| OPTIMISTIC | 1000 | | | | |
| ATOMIC | 10 | | | | |
| PESSIMISTIC | 10 | | | | |
| OPTIMISTIC | 10 | | | | |

## Run it

Requirements: Java 25 and Docker Desktop.

```bash
./mvnw verify                 # build and run all tests (Testcontainers starts Postgres)
docker compose up -d          # Postgres :5433, Redis :6380, Prometheus :9090, Grafana :3000
./mvnw spring-boot:run        # start the API on http://localhost:8080
```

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

| Method | Path | Purpose |
| --- | --- | --- |
| `POST` | `/v1/accounts` | Open an account |
| `GET` | `/v1/accounts/{id}` | Account details and balance |
| `POST` | `/v1/transfers` | Move money: debit `fromAccountId`, credit `toAccountId`. Requires `Idempotency-Key` |
| `GET` | `/v1/transfers/{id}` | A transfer and its entries |
| `GET` | `/actuator/health` | Health check |
| `GET` | `/actuator/prometheus` | Metrics for Prometheus |

Errors are [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem responses
with a machine-readable `code`: `INSUFFICIENT_FUNDS`, `CURRENCY_MISMATCH`,
`SAME_ACCOUNT`, `ACCOUNT_NOT_FOUND`, `TRANSACTION_NOT_FOUND`,
`VALIDATION_FAILED`, `MALFORMED_REQUEST`, `IDEMPOTENCY_KEY_REQUIRED`,
`INVALID_IDEMPOTENCY_KEY`, `IDEMPOTENCY_KEY_REUSED`, and `CONCURRENCY_CONFLICT`
(503 with `Retry-After`; safe to retry with the same key).

## Project layout

```
src/main/java/com/nupurad/ledger
├── account/    accounts: API, service, repository
├── idempotency/ Idempotency-Key handling: Postgres record, Redis cache, replay
├── ledger/     LedgerPoster (the only way money moves), entries, transactions
├── transfer/   transfer API on top of the ledger
└── common/     error handling
src/main/resources/db/migration   Flyway SQL migrations
load-tests/                        Gatling load tests (standalone Maven project)
observability/                     Prometheus config and the Grafana dashboard
scripts/benchmark.sh               Benchmarks every strategy on a fresh database
```

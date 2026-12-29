# Double-Entry Ledger

A payments ledger in Java 25 and Spring Boot 4: money moves only through
balanced double-entry transactions, stays correct under heavy concurrency, and
every claim is backed by a test or a benchmark.

> **Status: Phase 2.** A correct, concurrency-safe ledger core (Phase 1) with
> idempotent, safely retryable transfers backed by Postgres and Redis (Phase 2).
> Kafka, load tests and hot-account optimizations come in later phases.

## What it guarantees

| Guarantee | How it is enforced |
| --- | --- |
| Every transaction balances (debits = credits) | Checked in `LedgerPoster`, and re-checked by a deferred Postgres trigger at `COMMIT` |
| Entries are never edited or deleted | Postgres trigger rejects `UPDATE` and `DELETE` on `entries` |
| No overdrafts, even under concurrency | Atomic conditional `UPDATE … WHERE balance + :change >= 0`, plus a `CHECK` constraint |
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
- **Read Committed isolation.** Row locks taken by the conditional updates are
  enough; Serializable isn't needed.
- **Idempotency keys live in Postgres; Redis is only a cache.** The key is
  claimed inside the transfer's transaction and the transfer runs in a
  savepoint, so a business error (for example insufficient funds) rolls back
  the money movement but still stores the error for replay. Two requests with
  the same key at once: the second waits for the first, then replays its
  response. If Redis is down, requests fall back to Postgres.
- **Money only enters through transactions.** Accounts open at zero. A top-up is
  a transfer from a platform cash account (an asset) to a customer wallet (a liability).

## Run it

Requirements: Java 25 and Docker Desktop.

```bash
./mvnw verify                 # build and run all tests (Testcontainers starts Postgres)
docker compose up -d          # start Postgres (host port 5433) and Redis (host port 6380)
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

Errors are [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem responses
with a machine-readable `code`: `INSUFFICIENT_FUNDS`, `CURRENCY_MISMATCH`,
`SAME_ACCOUNT`, `ACCOUNT_NOT_FOUND`, `TRANSACTION_NOT_FOUND`,
`VALIDATION_FAILED`, `MALFORMED_REQUEST`, `IDEMPOTENCY_KEY_REQUIRED`,
`INVALID_IDEMPOTENCY_KEY`, `IDEMPOTENCY_KEY_REUSED`.

## Project layout

```
src/main/java/com/nupurad/ledger
├── account/    accounts: API, service, repository
├── idempotency/ Idempotency-Key handling: Postgres record, Redis cache, replay
├── ledger/     LedgerPoster (the only way money moves), entries, transactions
├── transfer/   transfer API on top of the ledger
└── common/     error handling
src/main/resources/db/migration   Flyway SQL migrations
```

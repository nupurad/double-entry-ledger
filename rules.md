# Ledger Rules

The accounting rules this ledger follows, and where each one is enforced.
Every balance and every test in the project follows from these rules.

## 1. Money

- Amounts are whole numbers in **minor units** (cents for USD): `10000` means $100.00.
- Amounts are stored as `BIGINT` and handled as `long` in Java. Floating point is never used.
- Every account has one currency (ISO 4217 code, for example `USD`). A transaction uses one
  currency, and every account in it must hold that currency.

## 2. Account types and normal balances

Each account has a type. The type decides its **normal balance**: the side that increases it.

| Type | What it represents (platform's point of view) | Normal balance | A debit… | A credit… |
| --- | --- | --- | --- | --- |
| `ASSET` | What the platform owns, e.g. cash at its bank | Debit | increases it | decreases it |
| `EXPENSE` | Costs the platform pays, e.g. card network fees | Debit | increases it | decreases it |
| `LIABILITY` | What the platform owes, e.g. customer wallets | Credit | decreases it | increases it |
| `EQUITY` | Owners' stake in the platform | Credit | decreases it | increases it |
| `REVENUE` | What the platform earns, e.g. fees | Credit | decreases it | increases it |

Rule of thumb, from *Assets = Liabilities + Equity*: assets and expenses grow with debits;
liabilities, equity and revenue grow with credits.

**Stored balance.** `accounts.balance` is kept on the account's normal side, so a positive
balance is the usual state for every type. An entry on the normal side adds its amount; an
entry on the other side subtracts it.

*Enforced in:* `AccountType.balanceChange()`.

## 3. Transactions and entries

A **transaction** is one movement of money. It is made of **entries** (postings), each a debit
or a credit of a positive amount on one account.

1. A transaction has at least two entries.
2. Every entry amount is greater than zero.
3. Total debits = total credits.
4. All entries share the transaction's currency.
5. The transaction, its entries and all balance changes commit together or not at all.

*Enforced in:* `LedgerPoster` (all five rules), Postgres `CHECK` constraints (positive amounts,
valid directions), and the deferred `entries_balanced` trigger, which re-checks rule 3 at
`COMMIT` even if the application is bypassed.

## 4. Entries are immutable

- An entry is never updated or deleted.
- A mistake is corrected with a **new** transaction (a reversal or a refund) that points back to
  the original. Planned for a later phase.
- An account's balance can always be rebuilt from its entries. The stored balance is a cache
  that must always equal that sum.

*Enforced in:* the `entries_immutable` trigger rejects `UPDATE` and `DELETE` on `entries`.
The concurrency test checks stored balance = sum of entries.

## 5. Transfers

A transfer is a two-entry transaction:

| Entry | Account | Direction |
| --- | --- | --- |
| 1 | `fromAccountId` | **Debit** |
| 2 | `toAccountId` | **Credit** |

The same rule covers every kind of money movement. What changes is the account types involved:

| Event | From (debited) | To (credited) | Effect |
| --- | --- | --- | --- |
| Alice tops up $100 | Platform cash (asset) | Alice wallet (liability) | Platform holds $100 more and owes Alice $100 more |
| Alice pays Bob $25 | Alice wallet (liability) | Bob wallet (liability) | Platform owes Alice $25 less and Bob $25 more |
| Bob withdraws $10 to his bank | Bob wallet (liability) | Platform cash (asset) | Platform owes Bob $10 less and holds $10 less |

Rejected transfers:
- The same account on both sides (`SAME_ACCOUNT`).
- Accounts in a different currency from the transfer (`CURRENCY_MISMATCH`).
- An account that doesn't exist (`ACCOUNT_NOT_FOUND`).

*Enforced in:* `TransferService`, `LedgerPoster`.

## 6. Overdrafts

- An entry that would take an account's balance below zero is rejected with
  `INSUFFICIENT_FUNDS`, and the whole transaction rolls back.
- This applies to any account type, whenever an entry decreases its balance. For example, a
  withdrawal fails if the platform's cash account would go negative.
- Accounts opened with `allowNegative: true` are exempt (for example, settlement accounts).

*Enforced in:* an atomic conditional update
(`UPDATE … SET balance = balance + :change WHERE id = :id AND balance + :change >= 0`) and the
`accounts_balance_non_negative` `CHECK` constraint.

## 7. Money only enters through transactions

- Accounts open with a balance of zero. There is no "set balance" operation.
- Money enters the system through a transaction from an asset account, such as a top-up from
  platform cash.

## 8. Concurrency

- One of three strategies applies balance changes, chosen at startup with
  `ledger.concurrency.strategy`. All three must pass the same correctness tests.

| Strategy | How it stays correct |
| --- | --- |
| `ATOMIC` (default) | One conditional `UPDATE` per account: Postgres locks the row, re-checks `balance + change >= 0` against the latest committed value, and writes |
| `PESSIMISTIC` | `SELECT … FOR NO KEY UPDATE` locks the rows first; funds are checked in Java while the locks are held |
| `OPTIMISTIC` | Balances and versions are read without locks; each `UPDATE` succeeds only if the version is unchanged. A lost race retries the whole posting in a savepoint, up to 5 attempts with jittered backoff, then fails with `503 CONCURRENCY_CONFLICT` |

- Every balance update increments the account's `version`, whatever the strategy.
- Balance updates run as the last step of a transaction, so row locks are held only until `COMMIT`.
- Balances are updated in one global order (account ids compared as strings, which matches
  Postgres's uuid ordering). Every transaction locks accounts in the same order, so two opposite
  transfers cannot deadlock.
- `PESSIMISTIC` uses `FOR NO KEY UPDATE`, not `FOR UPDATE`: each new entry's foreign key takes a
  `KEY SHARE` lock on its account, and `FOR UPDATE` conflicts with it, which would deadlock.
- Isolation level is Postgres's default, Read Committed.
- `503 CONCURRENCY_CONFLICT` is temporary and never stored for idempotent replay: retrying with the
  same `Idempotency-Key` runs the transfer again.

*Enforced in:* `LedgerPoster` and the `BalanceUpdater` implementations. Verified by
`AtomicConcurrencyTest`, `PessimisticConcurrencyTest` and `OptimisticConcurrencyTest`.

## 9. Idempotency (safe retries)

Every `POST /v1/transfers` must carry an `Idempotency-Key` header: 1 to 255 visible ASCII
characters, no spaces. Clients generate one key (for example a UUID) per intended transfer and
reuse it on every retry of that transfer.

| Situation | Result |
| --- | --- |
| New key | The transfer runs; its response is stored with the key |
| Same key, same body | The stored response is returned unchanged, with `Idempotent-Replayed: true`. No money moves |
| Same key, different body | `422 IDEMPOTENCY_KEY_REUSED`. Nothing is stored or moved |
| First attempt failed with a business error (4xx) | The same error is replayed, even if a retry would now succeed. Use a new key for a new attempt |
| Request invalid before it runs (400 validation, malformed JSON, missing key) | Nothing is stored; fix the request and send it again |
| Server error (5xx) | Nothing is stored; the retry runs again |
| Two requests with the same key at the same moment | The second waits for the first to finish, then gets its response |

The request body is compared as a SHA-256 hash of its JSON form.

*Enforced in:* `IdempotencyService`. The key row is claimed in the same database transaction as
the transfer, and the transfer runs inside a savepoint. Postgres's primary key on
`idempotency_keys` makes a concurrent duplicate wait, then replay. Redis keeps a copy of each
completed response for 24 hours for fast replays; Postgres keeps keys permanently and is the
source of truth, so Redis being empty or unavailable never changes the outcome.

## 10. Hot accounts (sharding)

An account that is written to constantly becomes a bottleneck: every transfer touching it waits for
the same row lock. Such an account can have its balance split across `shardCount` rows in
`account_shards`.

- An account is sharded at creation (`shardCount` on `POST /v1/accounts`) or later
  (`POST /v1/accounts/{id}/shards`, which moves the whole balance into shard 0 under a row lock).
  Sharding is one-way: an account cannot be re-sharded or un-sharded.
- A sharded account's money lives **only** in its shard rows. Its own `balance` column must stay
  zero, which a `CHECK` constraint enforces, so there is never a question of which one is real.
- **Credits** go to a shard chosen at random. That is the whole point: concurrent credits take
  different row locks instead of queueing on one.
- **Debits** try one random shard first. If that shard alone cannot cover the amount, the debit
  locks every shard in `shard_no` order and takes from as many as needed. A payment is never
  rejected for money the account actually holds.
- **Reads** sum the shard rows, so a balance is always exact and never stale.
- Overdraft protection is unchanged: the drain path checks the total before taking anything, and
  each shard row carries its own non-negative `CHECK`.
- Sharded accounts bypass the ATOMIC / PESSIMISTIC / OPTIMISTIC strategies and use the shard write
  path instead; both locking orders stay consistent, so transfers still cannot deadlock.

*Enforced in:* `ShardBalanceWriter` and `ShardAwareBalanceUpdater`. Verified by `ShardedAccountTest`.

## 11. Invariants

The ledger must satisfy all four of these at every moment, and
`POST /admin/invariants/check` proves it:

| # | Invariant |
| --- | --- |
| 1 | Total debits equal total credits across every entry ever written |
| 2 | Every single transaction's debits equal its credits |
| 3 | Every account's stored balance equals the sum of its entries, on the account's normal side (for a sharded account, the sum of its shards) |
| 4 | Every sharded account has exactly `shard_count` shard rows |

- The entries are the source of truth. When a stored balance disagrees with them, the entries are
  right and the balance is wrong.
- The check runs in one `REPEATABLE READ` transaction, so it sees a single consistent snapshot.
  Reading without a snapshot would report false drift whenever a transfer committed between two of
  its queries.
- It takes no locks, so it can run against live traffic.
- It reports; it never repairs. A ledger is fixed by posting a correcting transaction, not by
  editing a balance.

*Enforced in:* `InvariantChecker`. Verified by `InvariantCheckerTest`, which also stages corruption
behind the application's back to prove each rule fires.

## 12. Telling other services (the outbox)

A transfer must update the ledger and announce itself, and no transaction spans Postgres and
Kafka. Both orderings of a direct publish are wrong: publish-then-commit can announce a transfer
that rolls back, and commit-then-publish loses the event if the process dies in between.

- The event is written to the `outbox` table **in the same transaction as the entries**. They
  commit together or not at all.
- A transfer produces **one event per account involved**, netted across that account's postings,
  carrying the whole transaction. Consumers never call back into the ledger.
- `TransferPostedEvent` is a published contract, defined separately from the ledger's own records,
  so the database schema can change without breaking consumers.
- The relay claims a batch with `FOR UPDATE SKIP LOCKED`, publishes it, waits for every broker
  acknowledgement, marks the rows published and commits. Any failure rolls the batch back and the
  next pass retries it. `SKIP LOCKED` is what makes a second relay instance safe during a deploy.
- Messages are **keyed by account id**, so all events for one account land on one partition and
  arrive in the order they were written.
- Published rows are kept, not deleted. A partial index on the unpublished rows keeps the relay's
  poll cheap however long the history grows.

*Enforced in:* `OutboxWriter`, `OutboxRepository` and `OutboxRelay`. Verified by `OutboxWriteTest`
and `EventPipelineTest`.

## 13. Consuming events exactly once

Delivery is **at-least-once**: if Kafka acknowledges a message and the relay's commit then fails,
the event is published again. Consumers must therefore be safe to run twice on the same event.

- A consumer claims the event in `processed_events` (keyed by consumer and event id) **in the same
  transaction as its own write**. Either both land or neither does.
- A redelivered event finds the id already claimed and does nothing.
- This turns at-least-once delivery into exactly-once *effects*, which is the only guarantee worth
  claiming: exactly-once delivery is not something a broker can offer end to end.
- The projection logic is kept separate from the Kafka listener, so it can be tested without a
  broker.

*Enforced in:* `StatementProjector`. Verified by `StatementProjectorTest` and `EventPipelineTest`.

# Design decisions

Every decision below has an alternative that would also have worked. This
records which one was taken, what it was weighed against, and — where it was
measurable — what the measurement said. Numbers come from
[`docs/benchmarks/results.csv`](benchmarks/results.csv) and were taken on a
MacBook Air M4 (16 GB) with the load generator sharing the machine.

## The ledger

### Debits and credits, not signed amounts

**Chosen:** every entry has a direction (`DEBIT`/`CREDIT`) and a positive
amount, and every account has a type whose *normal balance* decides which
direction increases it.

**Alternative:** store signed amounts and call a transaction balanced when they
sum to zero. That is less code and the arithmetic is simpler.

**Why:** the signed version silently loses the distinction between "the platform
holds more cash" and "the platform owes a customer more", which is the whole
point of the account type. It also throws away the vocabulary every finance team
and every reviewer of this code already uses. The extra work is one enum and one
method, `AccountType.balanceChange`.

### Money as `BIGINT` minor units

**Chosen:** `long` cents everywhere, with `Math.addExact` so an overflow throws
instead of wrapping.

**Alternative:** `BigDecimal`, which handles fractional amounts and different
currency exponents directly.

**Why:** integers cannot drift. `BigDecimal` is correct but invites accidental
`double` conversion at the edges, and every comparison has to remember `compareTo`
rather than `equals`. The cost is that fractional calculations — a 2.9% fee —
have to round to whole cents explicitly and decide who gets the remainder, which
is a decision worth being forced to make rather than one to leave to a type.

### Stored balances are a cache; the entries are the truth

**Chosen:** `accounts.balance` is maintained in the same transaction as the
entries, and `POST /admin/invariants/check` re-derives every balance from the
entries to prove the two agree.

**Alternative:** derive balances from the entries on every read and store
nothing. Impossible to drift, and no second write per transfer.

**Why:** deriving means summing an account's entire history on every balance
read, which grows without bound. The cache makes reads O(1) and the invariant
checker makes the risk of divergence visible instead of theoretical. Measured on
115,150 transfers: 232,300 entries, zero drifted accounts, full check in 371 ms.

### Plain SQL through `JdbcClient`, not JPA

**Chosen:** hand-written SQL.

**Alternative:** Spring Data JPA, which would remove most of the repository code.

**Why:** the interesting part of this project *is* the SQL — `FOR NO KEY UPDATE`
versus `FOR UPDATE`, conditional updates, `SKIP LOCKED`, deferred constraint
triggers, partial indexes. JPA generates that layer and hides exactly what needs
to be explicit. The cost is more repository code and no free change tracking.

## Concurrency

### Read Committed, with explicit locking

**Chosen:** Postgres's default isolation, with correctness coming from row locks
and conditional updates.

**Alternative:** `SERIALIZABLE`, which would make lost updates impossible without
thinking about locks at all.

**Why:** `SERIALIZABLE` moves the problem rather than removing it — conflicting
transactions abort with `40001` and the application must retry, which under the
contention this ledger is built for means retry storms. Read Committed plus a
conditional update gets the same guarantee with no aborts. Knowing *why*
`SERIALIZABLE` was not needed is the point.

### Three interchangeable locking strategies

**Chosen:** `ATOMIC` (default), `PESSIMISTIC` and `OPTIMISTIC` behind one
interface, selected at startup, all passing the same correctness tests.

**Alternative:** pick one and move on.

**Why:** the right choice depends on contention, and that was worth measuring
rather than asserting. Under real contention (10 wallets, 300 transfers/s):

| Strategy | Errors | p99 |
| --- | --- | --- |
| ATOMIC | 0% | 129 ms |
| PESSIMISTIC | 0% | 513 ms |
| OPTIMISTIC | 3.0% (all `503`) | 1,472 ms |

`ATOMIC` wins because its row lock lasts one statement. `PESSIMISTIC` holds the
lock across a round trip to the application. `OPTIMISTIC` does work it then
throws away, and under overload it degrades worst (57.9% errors at 1,000/s on 10
wallets, against 37.6% for `ATOMIC`), because retries add load exactly when the
system is saturated.

At low contention the three are indistinguishable — all handled 1,000
transfers/s across 1,000 wallets at a 2 ms median with zero errors.

### `FOR NO KEY UPDATE`, not `FOR UPDATE`

**Chosen:** the pessimistic strategy locks account rows with `FOR NO KEY UPDATE`.

**Why:** inserting an entry takes a `KEY SHARE` lock on its account, because of
the foreign key. `FOR UPDATE` conflicts with `KEY SHARE`, so two transfers
touching the same two accounts deadlock. Reproduced directly in psql: with
`FOR UPDATE`, Postgres reported `deadlock detected` and aborted one session; with
`FOR NO KEY UPDATE`, both completed. `FOR NO KEY UPDATE` is the lock a plain
`UPDATE` of a non-key column takes, which is exactly what is happening.

### One global lock order

**Chosen:** balance updates are applied in ascending account id, comparing ids as
strings so the order matches Postgres's own `uuid` ordering.

**Why:** two opposite transfers between the same accounts will otherwise acquire
locks in opposite orders and deadlock. Java's `UUID.compareTo` compares signed
longs and disagrees with Postgres for some ids, which would have left a rare
deadlock that only appeared under load.

### Balance updates last in the transaction

**Chosen:** write the journal header, the entries and the outbox rows first;
update balances last.

**Why:** a row lock is held from the `UPDATE` until `COMMIT`. Doing the updates
last makes that window as short as possible, which directly raises how many
transfers a contended account can take. This is also why `ATOMIC` beat the
alternatives above.

## Correctness under retry

### The idempotency key is claimed in the transfer's own transaction

**Chosen:** insert the key and post the transfer in one database transaction,
with the transfer itself inside a savepoint.

**Alternative:** commit the key as `IN_PROGRESS` first, then post, then update it.
That frees the connection while a duplicate waits.

**Why:** one transaction means a key and its outcome can never disagree. The
savepoint is what makes business errors replayable: a `422 INSUFFICIENT_FUNDS`
rolls back the money movement but leaves the key and its stored response
committed, so a retry gets the same answer rather than silently succeeding later.
The two-phase alternative needs expiry and recovery logic for keys left
`IN_PROGRESS` by a crash — more moving parts for a benefit this system does not
need.

### A failed transfer keeps its answer

**Chosen:** a key that produced a `422` keeps returning that `422`, even after
the account has been funded. A new attempt needs a new key.

**Alternative:** remember only successes, so a retry can succeed later.

**Why:** one key, one outcome. The alternative means the same request can produce
two different results depending on timing, which is the property idempotency
exists to remove. This matches how Stripe behaves.

### `503` for a concurrency conflict, and it is *not* stored

**Chosen:** when optimistic locking exhausts its retries, return `503` with
`Retry-After`, and deliberately do not record it against the idempotency key.

**Why:** it is a temporary server-side condition, not a decision about the
request. Storing it would freeze a transfer that would succeed a second later.
Because it is not stored, a retry with the *same* key runs the transfer again —
which is exactly right, and safe, because the key still prevents a double post.

### Redis is a cache and fails open

**Chosen:** Postgres is the source of truth for idempotency; Redis holds a copy
of completed responses for fast replay. If Redis is slow or down, every call logs
a warning and behaves as a cache miss.

**Alternative:** fail the request when the cache is unavailable.

**Why:** a cache outage should make payments slower, not stop them. Correctness
never depended on Redis — the unique key in Postgres is what prevents duplicates.
There is a test that deletes the cached entry and proves the replay still works.

## Hot accounts

### Sharding is opt-in, per account, and one-way

**Chosen:** an account can be opened with `shardCount`, or split later with
`POST /v1/accounts/{id}/shards`. Everything else defaults to a single row.

**Alternative:** shard everything, or detect contention and promote
automatically.

**Why:** the benchmark showed sharding is not a free upgrade. At 500 transfers/s
with 80% going to one merchant, sharding changed nothing — about 335 writes/s on
one row, well inside what one row handles when the lock is held for a single
statement. It costs an extra table, a migration step and a more complicated debit
path, so it should be applied where it is needed and nowhere else.

Where the row *is* the bottleneck it is decisive. With `PESSIMISTIC` and 100% of
800 transfers/s hitting one merchant:

| Merchant | Errors | Throughput | p50 | p99 |
| --- | --- | --- | --- | --- |
| 1 row | 19.5% | 323/s | 7,227 ms | 26,698 ms |
| 16 shards | **0%** | **668/s** | **2 ms** | **232 ms** |

Automatic promotion was rejected because moving a balance between layouts while
transfers are in flight is a genuinely hard operation to get right, and the
trigger would be a guess.

### A sharded account's own balance column must stay zero

**Chosen:** a `CHECK` constraint enforces `shard_count = 1 OR balance = 0`.

**Why:** with the money in two places there is always a question of which one is
real. The constraint removes the question, and it catches any code path that
tries to update a sharded account through the ordinary strategy.

### Debits try one shard, then drain

**Chosen:** a debit tries one random shard; if that shard cannot cover the
amount, it locks the shards in order and takes from as many as needed.

**Alternatives:** reject when a single shard is short (fast, but rejects payments
the account can clearly afford — unacceptable for money), or always lock every
shard (correct, but serializes every debit and removes the benefit for accounts
that both receive and pay out).

**Why:** credits are the hot path for a merchant and stay a single statement;
debits pay a little more only when they have to.

## Events

### A transactional outbox, not a direct publish

**Chosen:** the event is written to an `outbox` table in the same transaction as
the entries, and a relay moves it to Kafka afterwards.

**Alternatives:** publish before committing (announces transfers that then roll
back), publish after committing (loses the event if the process dies in between),
or read the write-ahead log with Debezium.

**Why:** no transaction spans Postgres and Kafka, so both direct orderings are
wrong in a way no amount of care fixes. Debezium is the better answer at scale —
it adds no write to the hot path and no relay to operate — but it is a separate
system to run and reason about, and the outbox makes the atomicity visible in
code where a reader can see it.

### At-least-once delivery with deduplicating consumers

**Chosen:** the relay waits for every broker acknowledgement before marking a
batch published. If the acknowledgement arrives and the commit then fails, the
event is published again. Consumers claim the event id in the same transaction as
their own write.

**Alternative:** chase exactly-once delivery.

**Why:** exactly-once *delivery* is not something a broker can offer end to end.
Exactly-once *effects* are achievable and are what actually matters, and the
`processed_events` table is the whole mechanism. Being explicit that duplicates
will happen is more honest than configuration that appears to prevent them.

### Events keyed by account, one per account

**Chosen:** a transfer produces one event per account involved, keyed by account
id, netted across that account's postings.

**Alternative:** one event per transaction, keyed by transaction id.

**Why:** keying by account puts everything about one account on one partition, so
it arrives in the order it was written — the ordering guarantee a consumer
actually wants. It also means one event maps to exactly one statement line.

### The event is a published contract, not the domain record

**Chosen:** `TransferPostedEvent` is defined separately from the ledger's own
records, even though the two currently look similar.

**Why:** publishing the domain object means every schema change is a breaking
change for every consumer, discovered in production. The duplication is the price
of being able to change the database without coordinating with consumers.

### Published outbox rows are kept

**Chosen:** mark `published_at` and leave the row, with a partial index covering
only unpublished rows.

**Alternative:** delete after publishing, keeping the table small.

**Why:** an auditable record of what was sent and when is worth having in a
system that moves money, and the partial index means history costs the relay
nothing. Measured on 200,060 rows: a 24 MB table, a **16 kB** index, and the poll
scanning only the 60 rows still waiting. The outstanding work is a cleanup job to
archive old rows, which does not exist yet.

## The invariant checker

### One `REPEATABLE READ` snapshot

**Chosen:** the whole check runs in a single `REPEATABLE READ` transaction.

**Alternatives:** read live and re-check anything that looks wrong, or block
writes while it runs.

**Why:** without a snapshot, a transfer committing between two of the checker's
queries looks exactly like drift — balances read after it, entries read before
it. Verified directly: with a snapshot the checker saw a consistent pre-transfer
state while a transfer committed mid-check; without one it would have reported a
false mismatch. It takes no locks, so payments keep running. The cost is a
long-running snapshot, which on a busy database delays vacuum.

### It reports; it never repairs

**Chosen:** the checker returns what is wrong and changes nothing.

**Why:** a ledger is corrected by posting a correcting transaction, which leaves
a record of what was done and why. Silently rewriting a balance to match would
destroy the evidence of whatever bug caused the drift.

## Known limitations

These are deliberate, not oversights.

- **The read model shares the ledger's database.** In production the statement
  projection would belong to a separate service with its own store; here it
  shares one so the whole system runs with `docker compose up`.
- **Idempotency keys are global, not per client.** There is no authentication
  yet, so there is no client to scope them to.
- **Idempotency keys are never cleaned up.** Redis copies expire after 24 hours;
  the Postgres rows do not.
- **The optimistic strategy sleeps while holding a database connection.** Under
  heavy contention that ties up the pool — one more reason it is not the default.
- **The benchmarks share a machine with the load generator**, so absolute
  throughput understates what the service alone could do. The comparisons between
  configurations are still valid, because every run was measured the same way.
- **One relay instance.** `SKIP LOCKED` makes a second instance safe during a
  deploy, but strict per-account ordering with several relays would need the
  outbox partitioned by account.
- **No authentication, authorization or rate limiting.** Out of scope for a
  ledger core.

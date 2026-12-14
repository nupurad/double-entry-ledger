# Benchmark results

`results.csv` holds one row per Gatling run, exported from the HTML reports in
`load-tests/target/gatling/` (which are generated output and not committed).

**Environment:** MacBook Air M4, 16 GB. Java 26. Postgres 18 and Redis 8 in Docker.
Connection pool of 20. Gatling ran on the same machine, which caps achievable
throughput: the load generator and the service share CPU.

**Load shape:** open model, ramping from 10 to `target_rps` transfers per second over
30 s, then holding `target_rps` for 60 s. Every transfer carries a fresh
`Idempotency-Key` and moves 1–100 cents between two randomly chosen wallets.

| Column | Meaning |
| --- | --- |
| `strategy` | `ledger.concurrency.strategy` for the run |
| `wallets` | Accounts transfers were spread across; fewer means more contention |
| `target_rps` | Transfers per second during the hold phase |
| `requests` / `ok` / `errors` | Totals; an error is any response that wasn't `201` |
| `p50_ms` … `max_ms` | End-to-end latency, including the ramp-up |

Latency percentiles cover the whole run, ramp included, so they are slightly
pessimistic compared with steady-state numbers.

To regenerate after new runs:

```bash
ACCOUNTS=10 TARGET_RPS=300 ./scripts/benchmark.sh
python3 docs/benchmarks/export.py
```

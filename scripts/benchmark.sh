#!/usr/bin/env bash
# Benchmarks each concurrency strategy under the same load, each on a fresh database.
#
#   ./scripts/benchmark.sh                          # uniform load: 1000 wallets
#   ACCOUNTS=10 ./scripts/benchmark.sh              # high contention: 10 wallets
#   STRATEGIES="ATOMIC OPTIMISTIC" TARGET_RPS=2000 ./scripts/benchmark.sh
#
# Gatling HTML reports land in load-tests/target/gatling/; app logs in target/app-<STRATEGY>.log.
# Watch live in Grafana: http://localhost:3000
set -euo pipefail
cd "$(dirname "$0")/.."

STRATEGIES="${STRATEGIES:-ATOMIC PESSIMISTIC OPTIMISTIC}"
export ACCOUNTS="${ACCOUNTS:-1000}"
export TARGET_RPS="${TARGET_RPS:-1000}"
export RAMP_SECONDS="${RAMP_SECONDS:-30}"
export HOLD_SECONDS="${HOLD_SECONDS:-60}"

if curl -sf localhost:8080/actuator/health >/dev/null 2>&1; then
  echo "Something is already running on port 8080. Stop the app first." >&2
  exit 1
fi

echo "Building the app..."
./mvnw -q -DskipTests package
JAR=$(ls target/double-entry-ledger-*.jar | head -1)

docker compose up -d --wait prometheus grafana

for STRATEGY in $STRATEGIES; do
  echo
  echo "=== $STRATEGY: $ACCOUNTS wallets, ramp to $TARGET_RPS/s over ${RAMP_SECONDS}s, hold ${HOLD_SECONDS}s ==="

  # Fresh Postgres and Redis so every strategy starts from the same empty state.
  docker compose rm -sfv postgres redis >/dev/null 2>&1 || true
  docker compose up -d --wait postgres redis

  LEDGER_CONCURRENCY_STRATEGY="$STRATEGY" java -jar "$JAR" > "target/app-$STRATEGY.log" 2>&1 &
  APP_PID=$!
  trap 'kill $APP_PID 2>/dev/null || true' EXIT

  for _ in $(seq 1 60); do
    curl -sf localhost:8080/actuator/health >/dev/null 2>&1 && break
    sleep 1
  done

  ./mvnw -q -f load-tests/pom.xml gatling:test \
    -Dgatling.runDescription="$STRATEGY, $ACCOUNTS wallets, $TARGET_RPS rps" \
    -Dgatling.failOnError=false || true

  kill "$APP_PID" 2>/dev/null || true
  wait "$APP_PID" 2>/dev/null || true
  trap - EXIT
done

echo
echo "Done. Reports: load-tests/target/gatling/ (one folder per run). Dashboard: http://localhost:3000"

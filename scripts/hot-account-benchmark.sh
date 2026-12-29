#!/usr/bin/env bash
# Measures what sharding buys on a hot account: most payments go to one merchant,
# first with that merchant on a single row, then split across several.
#
#   ./scripts/hot-account-benchmark.sh                  # 1 shard, then 16
#   SHARD_COUNTS="1 4 16 64" TARGET_RPS=800 ./scripts/hot-account-benchmark.sh
#
# Reports land in load-tests/target/gatling/; live view at http://localhost:3000
set -euo pipefail
cd "$(dirname "$0")/.."

SHARD_COUNTS="${SHARD_COUNTS:-1 16}"
STRATEGY="${STRATEGY:-ATOMIC}"
export ACCOUNTS="${ACCOUNTS:-1000}"
export HOT_RATIO="${HOT_RATIO:-0.8}"
export TARGET_RPS="${TARGET_RPS:-500}"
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

for SHARDS in $SHARD_COUNTS; do
  echo
  echo "=== merchant across $SHARDS shard(s): $STRATEGY, ${HOT_RATIO} of ${TARGET_RPS}/s to one merchant ==="

  docker compose rm -sfv postgres redis >/dev/null 2>&1 || true
  docker compose up -d --wait postgres redis

  LEDGER_CONCURRENCY_STRATEGY="$STRATEGY" java -jar "$JAR" > "target/app-hot-$SHARDS.log" 2>&1 &
  APP_PID=$!
  trap 'kill $APP_PID 2>/dev/null || true' EXIT

  for _ in $(seq 1 60); do
    curl -sf localhost:8080/actuator/health >/dev/null 2>&1 && break
    sleep 1
  done

  MERCHANT_SHARDS="$SHARDS" ./mvnw -q -f load-tests/pom.xml gatling:test \
    -Dgatling.simulationClass=com.nupurad.ledger.load.HotMerchantSimulation \
    -Dgatling.runDescription="HOT $STRATEGY, $SHARDS shards, $TARGET_RPS rps, $ACCOUNTS wallets, hot=$HOT_RATIO" \
    -Dgatling.failOnError=false || true

  echo "--- invariant check after the run:"
  curl -s -X POST localhost:8080/admin/invariants/check > "target/invariant-hot-$SHARDS.json" || true
  python3 -m json.tool < "target/invariant-hot-$SHARDS.json" | head -20 || cat "target/invariant-hot-$SHARDS.json"

  kill "$APP_PID" 2>/dev/null || true
  wait "$APP_PID" 2>/dev/null || true
  trap - EXIT
done

echo
echo "Done. Compare the runs in load-tests/target/gatling/."

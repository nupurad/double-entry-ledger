#!/usr/bin/env bash
# Pushes a large number of transfers through the ledger, then proves the books
# still add up. This is the headline correctness claim, so it runs end to end
# against the real service.
#
#   ./scripts/invariant-run.sh                     # 1,000,000 transfers (~20 min at 1000/s)
#   TRANSFERS=100000 ./scripts/invariant-run.sh    # shorter smoke run
set -euo pipefail
cd "$(dirname "$0")/.."

TRANSFERS="${TRANSFERS:-1000000}"
STRATEGY="${STRATEGY:-ATOMIC}"
export TARGET_RPS="${TARGET_RPS:-1000}"
export ACCOUNTS="${ACCOUNTS:-1000}"
export RAMP_SECONDS="${RAMP_SECONDS:-30}"
export HOLD_SECONDS=$(( TRANSFERS / ${TARGET_RPS%.*} ))

if curl -sf localhost:8080/actuator/health >/dev/null 2>&1; then
  echo "Something is already running on port 8080. Stop the app first." >&2
  exit 1
fi

echo "Plan: ~$TRANSFERS transfers at $TARGET_RPS/s across $ACCOUNTS accounts (about $(( HOLD_SECONDS / 60 )) minutes)."
./mvnw -q -DskipTests package
JAR=$(ls target/double-entry-ledger-*.jar | head -1)

docker compose rm -sfv postgres redis >/dev/null 2>&1 || true
docker compose up -d --wait postgres redis

LEDGER_CONCURRENCY_STRATEGY="$STRATEGY" java -jar "$JAR" > target/app-invariant-run.log 2>&1 &
APP_PID=$!
trap 'kill $APP_PID 2>/dev/null || true' EXIT
for _ in $(seq 1 60); do
  curl -sf localhost:8080/actuator/health >/dev/null 2>&1 && break
  sleep 1
done

./mvnw -q -f load-tests/pom.xml gatling:test \
  -Dgatling.runDescription="$STRATEGY, $ACCOUNTS wallets, $TARGET_RPS rps (invariant run)" \
  -Dgatling.failOnError=false || true

echo
echo "=== Invariant check ==="
curl -s -X POST localhost:8080/admin/invariants/check > target/invariant-report.json || true
python3 -m json.tool < target/invariant-report.json || cat target/invariant-report.json
echo "(saved to target/invariant-report.json)"

kill "$APP_PID" 2>/dev/null || true
wait "$APP_PID" 2>/dev/null || true
trap - EXIT

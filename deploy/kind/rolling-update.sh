#!/usr/bin/env bash
# Replaces every pod of both services while payments arrive. Ends with an error if a single request fails.
set -euo pipefail
cd "$(dirname "$0")/../.."
K="kubectl --context kind-pikepayment"
RATE=${RATE:-50} SECONDS_OF_LOAD=${SECONDS_OF_LOAD:-120}

token=$($K get secret pikepayment -o jsonpath='{.data.admin-token}' | base64 -d)
key=$(curl -fsS http://localhost:18080/admin/merchants -H "X-Admin-Token: $token" -H 'Content-Type: application/json' \
  -d '{"name":"Rollout","commissionBps":250,"commissionFixed":25}' | sed -E 's/.*"apiKey":"([^"]+)".*/\1/')
./mvnw -q -pl system-tests test-compile dependency:build-classpath -Dmdep.outputFile=target/classpath.txt -Dmdep.includeScope=test

java --add-opens=java.base/java.lang=ALL-UNNAMED -Drate="$RATE" -Dseconds="$SECONDS_OF_LOAD" -DapiKey="$key" \
  -DbaseUrl=http://localhost:18080 -cp "system-tests/target/test-classes:$(cat system-tests/target/classpath.txt)" \
  io.gatling.app.Gatling --simulation io.pikepayment.system.AuthorizeSimulation --results-folder system-tests/target/rollout &
load=$!
sleep 10
for service in payment-service ledger-service; do
  $K rollout restart deployment/$service
  $K rollout status deployment/$service --timeout=180s
done
kill -0 $load || { echo "the load ended before the update did: raise SECONDS_OF_LOAD" >&2; exit 1; }
wait $load

#!/usr/bin/env bash
# Starts everything and shows the life of three payments. Needs Docker and JDK 21. Ctrl+C or the end of the script stops the services.
# With --journey it skips the steps and keeps the services running for the payment journey page on http://localhost:18081/demo.
set -euo pipefail
cd "$(dirname "$0")"
say() { printf '\n\033[1m%s\033[0m\n' "$*"; }
API=http://localhost:18081
PROVIDER=http://localhost:18083
journey=false
[[ "${1:-}" == "--journey" ]] && journey=true

say "Starting PostgreSQL and RabbitMQ, building the services"
docker compose up -d --wait
./mvnw -q -DskipTests package
mkdir -p target/demo
pids=()
trap 'kill "${pids[@]}" 2>/dev/null || true' EXIT
for service in provider-simulator ledger-service payment-service; do
  DEMO_ENABLED=true java -Xmx256m -jar $service/target/$service-*.jar > target/demo/$service.log 2>&1 &
  pids+=($!)
done
for port in 18081 18082 18083; do
  for _ in $(seq 90); do curl -fs http://localhost:$port/actuator/health/readiness >/dev/null && continue 2; sleep 1; done
  echo "port $port did not become ready, see target/demo" >&2; exit 1
done

if $journey; then
  say "Open http://localhost:18081/demo   (Ctrl+C stops the services)"
  wait
fi

field() { sed -E "s/.*\"$1\":\"?([^\",}]+).*/\1/"; }
key=$(curl -fsS $API/admin/merchants -H 'X-Admin-Token: dev-admin-token' -H 'Content-Type: application/json' \
  -d '{"name":"Demo","commissionBps":250,"commissionFixed":25}' | field apiKey)
call() { curl -fsS "$API$1" -H "Authorization: Bearer $key" -H 'Content-Type: application/json' "${@:2}"; echo; }
pay() { call /v1/payments -H "Idempotency-Key: $1" -d "{\"amount\":10000,\"currency\":\"TRY\",\"cardToken\":\"$2\"}"; }
settled() {
  for _ in $(seq 60); do
    status=$(call "/v1/payments/$1" | field status)
    case $status in COMPLETED|DECLINED|FAILED|VOIDED) break ;; esac
    sleep 0.5
  done
  echo "payment $1 is $status"
}

say "1. A normal payment of 100 TL"
id=$(pay order-1 tok_ok | tee /dev/stderr | field id); settled "$id"
say "2. The same request again: the same payment, nobody pays twice"
pay order-1 tok_ok
say "3. The provider charges the card, but its answer is lost"
lost=$(pay order-2 tok_authorize_lost_response | tee /dev/stderr | field id); settled "$lost"
say "4. A refund of 40 TL of the first payment"
call "/v1/payments/$id/refunds" -H 'Idempotency-Key: refund-1' -d '{"amount":4000}'; sleep 3
say "5. What the merchant owns, according to the ledger"
call /v1/balance
say "6. What the provider has done: duplicates must be 0"
curl -fsS $PROVIDER/admin/audit; echo

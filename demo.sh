#!/usr/bin/env bash
# Starts everything and shows the life of three payments. Needs Docker, JDK 21 and Node.js (for the wallet screens).
# Ctrl+C or the end of the script stops the services.
# With --wallet (or --journey) it skips the steps and keeps the services running:
#   the wallet on http://localhost:18084 and the payment journey page on http://localhost:18081/demo.
set -euo pipefail
cd "$(dirname "$0")"
say() { printf '\n\033[1m%s\033[0m\n' "$*"; }
field() { sed -E "s/.*\"$1\":\"?([^\",}]+).*/\1/"; }
API=http://localhost:18081
PROVIDER=http://localhost:18083
WALLET=http://localhost:18084
keep_running=false
[[ "${1:-}" == "--journey" || "${1:-}" == "--wallet" ]] && keep_running=true

say "Starting PostgreSQL and RabbitMQ"
docker compose up -d --wait
# A database made before the wallet existed does not have its database yet.
if ! docker compose exec -T postgres psql -U postgres -tAc "SELECT 1 FROM pg_database WHERE datname = 'wallet'" | grep -q 1; then
  docker compose exec -T postgres psql -U postgres -v ON_ERROR_STOP=1 -q < infra/postgres/wallet.sql
fi

say "Building the wallet screens and the services"
if command -v npm >/dev/null; then
  (cd wallet-web && npm ci --no-audit --no-fund --loglevel=error && npm run build >/dev/null)
else
  echo "npm not found: the wallet API starts, its screens do not" >&2
fi
./mvnw -q -DskipTests package
mkdir -p target/demo
pids=()
trap 'kill "${pids[@]}" 2>/dev/null || true' EXIT
ready() {
  for _ in $(seq 90); do curl -fs "http://localhost:$1/actuator/health/readiness" >/dev/null && return 0; sleep 1; done
  echo "port $1 did not become ready, see target/demo" >&2; exit 1
}
start() {
  local service=$1; shift
  env DEMO_ENABLED=true "$@" java -Xmx256m -jar $service/target/$service-*.jar > target/demo/$service.log 2>&1 &
  pids+=($!)
  payment_pid=$!
}

for service in provider-simulator ledger-service; do start $service; done
ready 18082; ready 18083

# The wallet is a merchant of the payment service. It is made once; its secrets are shown once, so they are kept here.
wallet_env=target/demo/wallet-merchant.env
[[ -f $wallet_env ]] && source $wallet_env
start_payments() {
  # Local addresses may receive webhooks, and the journey page may show the wallet's top-ups.
  start payment-service WEBHOOK_TRUSTED_HOSTS=localhost WEBHOOK_HTTP_ALLOWED=true DEMO_VISIBLE_MERCHANTS="${WALLET_MERCHANT_ID:-}"
  ready 18081
}
start_payments
if [[ -z "${WALLET_PAYMENT_API_KEY:-}" ]] || ! curl -fs $API/v1/webhooks -H "Authorization: Bearer $WALLET_PAYMENT_API_KEY" >/dev/null; then
  merchant=$(curl -fsS $API/admin/merchants -H 'X-Admin-Token: dev-admin-token' -H 'Content-Type: application/json' \
    -d "{\"name\":\"PikePayment Wallet\",\"commissionBps\":0,\"commissionFixed\":0,\"webhookUrl\":\"$WALLET/payment-webhooks\"}")
  printf 'WALLET_MERCHANT_ID=%s\nWALLET_PAYMENT_API_KEY=%s\nWALLET_WEBHOOK_SECRET=%s\n' \
    "$(echo "$merchant" | field id)" "$(echo "$merchant" | field apiKey)" "$(echo "$merchant" | field webhookSecret)" > $wallet_env
  source $wallet_env
  # Started again, now with the wallet merchant visible on the journey page.
  kill $payment_pid; wait $payment_pid 2>/dev/null || true
  start_payments
fi
start wallet-service WALLET_MERCHANT_ID="$WALLET_MERCHANT_ID" WALLET_PAYMENT_API_KEY="$WALLET_PAYMENT_API_KEY" \
  WALLET_WEBHOOK_SECRET="$WALLET_WEBHOOK_SECRET" WALLET_JOURNEY_URL=$API/demo
ready 18084

if $keep_running; then
  say "Wallet:          $WALLET
Payment journey: $API/demo
(Ctrl+C stops the services)"
  wait
fi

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

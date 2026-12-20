#!/usr/bin/env bash
# Creates a local cluster with generated secrets and installs everything. Needs docker, kind, kubectl, helm and JDK 21.
set -euo pipefail
cd "$(dirname "$0")/../.."
K="kubectl --context kind-pikepayment"

./mvnw -q -DskipTests package
kind get clusters | grep -qx pikepayment || kind create cluster --config deploy/kind/cluster.yaml
for service in payment-service ledger-service provider-simulator; do
  docker build -q -f deploy/Dockerfile --build-arg SERVICE=$service -t pikepayment/$service:dev .
  kind load docker-image --name pikepayment pikepayment/$service:dev
done

if ! $K get secret pikepayment >/dev/null 2>&1; then
  new() { openssl rand -hex 24; }
  payments_owner=$(new) payments_app=$(new) ledger_owner=$(new) ledger_app=$(new) provider_owner=$(new) provider_app=$(new)
  $K create secret generic pikepayment \
    --from-literal=postgres-password="$(new)" --from-literal=rabbitmq-password="$(new)" \
    --from-literal=payments-owner-password="$payments_owner" --from-literal=payments-app-password="$payments_app" \
    --from-literal=ledger-owner-password="$ledger_owner" --from-literal=ledger-app-password="$ledger_app" \
    --from-literal=provider-owner-password="$provider_owner" --from-literal=provider-app-password="$provider_app" \
    --from-literal=admin-token="$(new)" --from-literal=provider-callback-secret="$(new)" --from-literal=webhook-encryption-key="$(new)"
  # The same script as for local development, with the generated passwords in place of the known ones.
  sed -e "s/PASSWORD 'payments_owner'/PASSWORD '$payments_owner'/" -e "s/PASSWORD 'payments_app'/PASSWORD '$payments_app'/" \
      -e "s/PASSWORD 'ledger_owner'/PASSWORD '$ledger_owner'/" -e "s/PASSWORD 'ledger_app'/PASSWORD '$ledger_app'/" \
      -e "s/PASSWORD 'provider_owner'/PASSWORD '$provider_owner'/" -e "s/PASSWORD 'provider_app'/PASSWORD '$provider_app'/" \
      infra/postgres/init.sql | $K create secret generic postgres-init --from-file=init.sql=/dev/stdin
fi

$K apply -f deploy/kind/infra.yaml
$K rollout status statefulset/postgres --timeout=180s
$K rollout status statefulset/rabbitmq --timeout=180s
helm upgrade --install pikepayment deploy/helm/pikepayment --kube-context kind-pikepayment --wait --timeout 5m
echo "payment API: http://localhost:18080"

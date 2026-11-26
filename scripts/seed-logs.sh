#!/usr/bin/env bash
# Writes a small, realistic burst of logs into the search engine so the agent has an
# incident to analyse: a payment service whose database connection pool runs dry.
#
#   ./scripts/seed-logs.sh [search-url]      default: http://localhost:9200
set -euo pipefail

URL="${1:-http://localhost:9200}"
INDEX="logs-demo-$(date -u +%Y.%m.%d)"
STACK='java.sql.SQLTransientConnectionException: HikariPool-1 - Connection is not available, request timed out after 30000ms.\n\tat com.zaxxer.hikari.pool.HikariPool.createTimeoutException(HikariPool.java:696)\n\tat com.zaxxer.hikari.pool.HikariPool.getConnection(HikariPool.java:181)\n\tat com.acme.payment.PaymentRepository.save(PaymentRepository.java:42)\n\tat com.acme.payment.PaymentService.charge(PaymentService.java:88)'

ts() { date -u -d "$1 seconds ago" +%Y-%m-%dT%H:%M:%S.000Z 2>/dev/null || date -u -v-"$1"S +%Y-%m-%dT%H:%M:%S.000Z; }

doc() { # seconds-ago level service message [stack]
  printf '{"index":{}}\n{"@timestamp":"%s","level":"%s","service":"%s","message":"%s"%s}\n' \
    "$(ts "$1")" "$2" "$3" "$4" "${5:+,\"stack_trace\":\"$5\"}"
}

{
  doc 50 INFO  payment-service "Started nightly settlement job, batch size 5000"
  doc 45 INFO  payment-service "POST /api/payments 201 in 84 ms"
  doc 40 WARN  payment-service "HikariPool-1 - Pool stats (total=10, active=10, idle=0, waiting=23)"
  doc 35 WARN  payment-service "Slow query (12840 ms): UPDATE settlements SET status = ? WHERE batch_id = ?"
  doc 30 ERROR payment-service "Failed to charge payment 81734 for order 55210" "$STACK"
  doc 25 ERROR payment-service "Failed to charge payment 81735 for order 55214" "$STACK"
  doc 22 WARN  payment-service "HikariPool-1 - Pool stats (total=10, active=10, idle=0, waiting=41)"
  doc 20 ERROR payment-service "Failed to charge payment 81739 for order 55219" "$STACK"
  doc 18 ERROR checkout-service "Payment request to payment-service failed: 503 Service Unavailable after 30012 ms"
  doc 15 ERROR payment-service "Failed to charge payment 81742 for order 55223" "$STACK"
  doc 12 ERROR checkout-service "Payment request to payment-service failed: 503 Service Unavailable after 30007 ms"
} | curl -sS --fail-with-body -H 'Content-Type: application/x-ndjson' \
      -X POST "$URL/$INDEX/_bulk?refresh=true" --data-binary @- > /dev/null

echo "Indexed 11 log lines into $URL/$INDEX"
echo "Reports appear within about a minute:  curl -s localhost:8080/api/v1/reports"

#!/usr/bin/env bash
# Seed flex_odbc_test.dbo.customers and .orders in the anonymous flex-odbc-trino-anon
# container (port 8081) from the flex-odbc-dev CSV fixtures.
set -euo pipefail
cd "$(dirname "$0")/../.."
DATA="${FLEX_ODBC_TEST_DATA:-flex-odbc-dev/test-data}"
URL="${TRINO_ANON_URL:-http://localhost:8081}"

run_sql() {
  local query="$1"
  local response next data error
  response=$(curl -s -X POST "$URL/v1/statement" \
    -H "X-Trino-User: test" -H "Content-Type: text/plain" --data-binary "$query")
  for _ in $(seq 1 120); do
    next=$(printf '%s' "$response" | python -c "import sys,json; print(json.load(sys.stdin).get('nextUri',''))" 2>/dev/null)
    error=$(printf '%s' "$response" | python -c "import sys,json; d=json.load(sys.stdin); e=d.get('error'); print(e.get('message','') if isinstance(e,dict) else '')" 2>/dev/null)
    if [ -n "$error" ]; then echo "Trino error: $error" >&2; return 1; fi
    if [ -z "$next" ]; then return 0; fi
    response=$(curl -s "$next" -H "X-Trino-User: test")
  done
  echo "Trino query timed out" >&2
  return 1
}

run_sql "CREATE SCHEMA IF NOT EXISTS flex_odbc_test.dbo"

CUSTOMERS_SQL=$(python - "$DATA/customers.csv" <<'PY'
import csv, sys
rows = list(csv.DictReader(open(sys.argv[1], encoding="utf-8")))
values = []
for r in rows:
    ts = r["created_at"].replace("T", " ").replace("Z", "")
    values.append("(%s, '%s', '%s', TIMESTAMP '%s', %s, %s, %s)" % (
        r["customer_id"], r["name"].replace("'", "''"), r["country"], ts,
        r["credit_limit"], r["active"].lower(), r["rating"]))
print("INSERT INTO flex_odbc_test.dbo.customers VALUES " + ", ".join(values))
PY
)
ORDERS_SQL=$(python - "$DATA/orders.csv" <<'PY'
import csv, sys
rows = list(csv.DictReader(open(sys.argv[1], encoding="utf-8")))
values = []
for r in rows:
    ts = r["order_ts"].replace("T", " ").replace("Z", "")
    values.append("(%s, %s, %s, TIMESTAMP '%s', %s, %s, %s)" % (
        r["order_id"], r["customer_id"], r["revenue"], ts,
        r["discount_rate"], r["quantity"], r["paid"].lower()))
print("INSERT INTO flex_odbc_test.dbo.orders VALUES " + ", ".join(values))
PY
)

run_sql "CREATE TABLE flex_odbc_test.dbo.customers (customer_id INTEGER, name VARCHAR, country VARCHAR, created_at TIMESTAMP(3), credit_limit DECIMAL(10,2), active BOOLEAN, rating DOUBLE)" || true
run_sql "$CUSTOMERS_SQL" || true
run_sql "CREATE TABLE flex_odbc_test.dbo.orders (order_id INTEGER, customer_id INTEGER, revenue DECIMAL(10,2), order_ts TIMESTAMP(3), discount_rate DOUBLE, quantity INTEGER, paid BOOLEAN)" || true
run_sql "$ORDERS_SQL" || true
echo "seeded flex_odbc_test.dbo fixtures at $URL"

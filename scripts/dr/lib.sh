#!/bin/sh
# Shared helpers of the disaster-recovery scripts of the local sandbox. Sourced, never run.
# Nothing here holds a production key, a production credential or a production signing path: the
# credentials are the synthetic ones of the sandbox, and approvals are signed elsewhere.

# The databases in the order of a coordinated backup: owners before Transactions, so that an owner
# effect, which always follows Transactions' record of its operation, is named in the later dump of
# Transactions (ADR-019, spec 9).
DR_ORDER="ledger wallet transactions reconciliation"
DR_ENVIRONMENT=${DR_ENVIRONMENT:-sandbox}
DR_DEPLOYMENT=${DR_DEPLOYMENT:-local-sandbox}

# Git Bash on Windows would otherwise rewrite container paths such as /tmp.
export MSYS_NO_PATHCONV=1

dr_fail() { echo "DR FAILURE: $*" >&2; exit 1; }
dr_pass() { echo "ok - $*"; }

# The keys of a sandbox run, if the image gate generated them, so that a service started again has the
# same configuration as before.
dr_compose() {
  if [ -f .artifacts/recovery/recovery.env ]; then
    docker compose -p "$DR_PROJECT" --env-file .artifacts/recovery/recovery.env -f deploy/compose.sandbox.yaml "$@"
  else
    docker compose -p "$DR_PROJECT" -f deploy/compose.sandbox.yaml "$@"
  fi
}

dr_psql() {
  database=$1
  shift
  dr_compose exec -T postgres psql -v ON_ERROR_STOP=1 -At -U sandbox_admin -d "$database" "$@" | tr -d '\r'
}

# Row count and an order-independent content digest of every table, flyway history included.
dr_fingerprint() {
  for table in $(dr_psql "$1" -c "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY 1"); do
    dr_psql "$1" -c "SELECT '$table', count(*),
      coalesce(md5(string_agg(md5(t::text), '' ORDER BY md5(t::text))), '-') FROM \"$table\" t"
  done
}

dr_sha256() { sha256sum | cut -d' ' -f1; }

# An HTTP call from inside the sandbox network, to the control plane. Prints the status line and the body.
# usage: dr_control <method> <path> <credential name> [json]
dr_control() {
  method=$1
  path=$2
  who=$3
  body=${4:-}
  if [ "$method" = GET ]; then
    dr_compose exec -T wallet sh -c 'wget -S -q -O - --header "Authorization: Bearer $1" "$2" 2>&1 || :' call \
      "synthetic-sandbox-$who-token" "http://recovery-control:8080/v1/recovery-control$path" | tr -d '\r'
  else
    dr_compose exec -T wallet sh -c 'wget -S -q -O - --header "Authorization: Bearer $1" \
      --header "Content-Type: application/json" --post-data "$3" "$2" 2>&1 || :' call \
      "synthetic-sandbox-$who-token" "http://recovery-control:8080/v1/recovery-control$path" "$body" | tr -d '\r'
  fi
}

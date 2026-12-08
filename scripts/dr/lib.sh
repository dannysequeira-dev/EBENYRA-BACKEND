#!/bin/sh
# Shared helpers of the disaster-recovery scripts of the local sandbox. Sourced, never run.
# Nothing here holds a production key, a production credential or a production signing path: the
# credentials are the synthetic ones of the sandbox, and approvals are signed elsewhere.

dr_fail() { echo "DR FAILURE: $*" >&2; exit 1; }
dr_pass() { echo "ok - $*"; }

# A value that ends up inside a manifest, a file name or a database name holds no character that needs escaping.
dr_require_name() {
  case "$2" in
    '' | *[!A-Za-z0-9._-]*) dr_fail "$1 may hold only letters, digits, '.', '_' and '-'" ;;
  esac
}

# The databases in the order of a coordinated backup: owners before Transactions, so that an owner
# effect, which always follows Transactions' record of its operation, is named in the later dump of
# Transactions (ADR-019, spec 9).
DR_ORDER="ledger wallet transactions reconciliation"
DR_ENVIRONMENT=${DR_ENVIRONMENT:-sandbox}
DR_DEPLOYMENT=${DR_DEPLOYMENT:-local-sandbox}
dr_require_name DR_ENVIRONMENT "$DR_ENVIRONMENT"
dr_require_name DR_DEPLOYMENT "$DR_DEPLOYMENT"

# Git Bash on Windows would otherwise rewrite container paths such as /tmp.
export MSYS_NO_PATHCONV=1

# The keys of a sandbox run, if the image gate generated them, so that a service started again has the
# same configuration as before.
dr_compose() {
  if [ -f .artifacts/recovery/public/recovery.env ]; then
    docker compose -p "$DR_PROJECT" --env-file .artifacts/recovery/public/recovery.env -f deploy/compose.sandbox.yaml "$@"
  else
    docker compose -p "$DR_PROJECT" -f deploy/compose.sandbox.yaml "$@"
  fi
}

dr_psql() {
  database=$1
  shift
  dr_compose exec -T postgres psql -v ON_ERROR_STOP=1 -At -U sandbox_admin -d "$database" "$@" | tr -d '\r'
}

# What a restored database must show again: the rows of every table (count and an order-independent digest, the
# migration history included), the definition of every function, the definition of every trigger, the privileges on
# every table and sequence, and the position of every sequence. It is not a proof that nothing else differs.
dr_fingerprint() {
  for table in $(dr_psql "$1" -c "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY 1"); do
    dr_psql "$1" -c "SELECT '$table', count(*),
      coalesce(md5(string_agg(md5(t::text), '' ORDER BY md5(t::text))), '-') FROM \"$table\" t"
  done
  dr_psql "$1" -c "SELECT 'functions', count(*),
    coalesce(md5(string_agg(pg_get_functiondef(p.oid), '' ORDER BY p.proname, p.oid::regprocedure::text)), '-')
    FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace AND p.prokind = 'f'"
  dr_psql "$1" -c "SELECT 'triggers', count(*),
    coalesce(md5(string_agg(pg_get_triggerdef(t.oid), '' ORDER BY t.tgrelid::regclass::text, t.tgname)), '-')
    FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid
    WHERE NOT t.tgisinternal AND c.relnamespace = 'public'::regnamespace"
  dr_psql "$1" -c "SELECT 'privileges', count(*),
    coalesce(md5(string_agg(c.relname || ':' || coalesce(c.relacl::text, ''), '' ORDER BY c.relname)), '-')
    FROM pg_class c WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r', 'S')"
  dr_psql "$1" -c "SELECT 'sequences', count(*),
    coalesce(md5(string_agg(sequencename || ':' || coalesce(last_value::text, '-'), '' ORDER BY sequencename)), '-')
    FROM pg_sequences WHERE schemaname = 'public'"
}

dr_sha256() { sha256sum | cut -d' ' -f1; }

# One field of the entry of a database in a manifest.
# usage: dr_manifest_field <manifest> <database> <field>
dr_manifest_field() {
  grep -o "{\"name\":\"$2\"[^}]*}" "$1" | sed -n "s/.*\"$3\":\"\{0,1\}\([^\",}]*\)\"\{0,1\}[,}].*/\1/p"
}

# Restores one dump into a scratch database named <prefix>_<database> and reads every fact from the copy. It sets
# R_FILE, R_FLYWAY, R_GATE_EPOCH, R_GATE_PHASE, R_WATERMARK, R_TABLES and R_LINE (the line of the report).
# usage: dr_scratch_report <prefix> <database> <dump file>
dr_scratch_report() {
  prefix=$1
  db=$2
  file=$3
  scratch="${prefix}_$db"
  R_FILE=$(dr_sha256 < "$file")
  dr_psql postgres -c "DROP DATABASE IF EXISTS $scratch WITH (FORCE)" >/dev/null
  dr_psql postgres -c "CREATE DATABASE $scratch OWNER ${db}_owner" >/dev/null
  dr_compose cp "$file" "postgres:/tmp/dr_$scratch.dump" >/dev/null
  dr_compose exec -T postgres pg_restore -U sandbox_admin --exit-on-error --dbname="$scratch" "/tmp/dr_$scratch.dump"
  dr_compose exec -T postgres rm -f "/tmp/dr_$scratch.dump"
  R_FLYWAY=$(dr_psql "$scratch" -c "SELECT max(version::int) FROM flyway_schema_history WHERE success")
  gate=$(dr_psql "$scratch" -c "SELECT epoch || ' ' || phase FROM recovery_gate")
  R_GATE_EPOCH=${gate% *}
  R_GATE_PHASE=${gate#* }
  R_WATERMARK=$(dr_psql "$scratch" -c "SELECT last_value FROM recovery_watermark")
  R_TABLES=$(dr_fingerprint "$scratch" | dr_sha256)
  R_LINE="$db flyway=$R_FLYWAY gate=$gate watermark=$R_WATERMARK file=$R_FILE tables=$R_TABLES"
}

dr_drop_scratch() {
  for db in $DR_ORDER; do
    dr_psql postgres -c "DROP DATABASE IF EXISTS ${1}_$db WITH (FORCE)" >/dev/null 2>&1 || :
  done
}

# Consistency, offline: no cross-database SQL. Operation identifiers are exported from the scratch copies of one
# prefix and compared as files. It appends its two lines to the report and sets C_UNCOVERED, C_OBLIGATIONS and
# C_OBLIGATIONS_DIGEST.
# usage: dr_consistency <prefix> <work directory> <report file>
dr_consistency() {
  p=$1
  w=$2
  dr_psql "${p}_ledger" -c "SELECT DISTINCT operation_id FROM journal" | sort -u > "$w/ledger.ids"
  dr_psql "${p}_wallet" -c "SELECT DISTINCT operation_id FROM operation_claim" | sort -u > "$w/wallet.ids"
  dr_psql "${p}_transactions" -c "SELECT id FROM money_operation" | sort -u > "$w/transactions.ids"
  dr_psql "${p}_transactions" -c "SELECT DISTINCT o.id FROM money_operation o JOIN step_receipt r ON r.operation_id = o.id
    WHERE r.step IN ('LEDGER_POST', 'LEDGER_REVERSE')" | sort -u > "$w/transactions.ledger.ids"
  sort -u "$w/ledger.ids" "$w/wallet.ids" > "$w/owners.ids"
  C_UNCOVERED=$(comm -23 "$w/owners.ids" "$w/transactions.ids" | wc -l | tr -d ' ')
  comm -23 "$w/transactions.ledger.ids" "$w/ledger.ids" > "$w/obligations.ids"
  C_OBLIGATIONS=$(wc -l < "$w/obligations.ids" | tr -d ' ')
  C_OBLIGATIONS_DIGEST=$(dr_sha256 < "$w/obligations.ids")
  echo "owner operations not in the Transactions dump: $C_UNCOVERED" >> "$3"
  echo "recorded ledger steps without a journal in the Ledger dump: $C_OBLIGATIONS" >> "$3"
}

# An HTTP call from inside the sandbox network, to the control plane, made with nc so that the whole answer (the status
# line and the body with its error code) is seen. The request, credential included, travels on the standard input of
# the call: the credential is never an argument of a command of this machine or of the container.
# usage: dr_control <method> <path> <credential name> [json]
dr_control() {
  method=$1
  path=$2
  who=$3
  body=${4:-}
  {
    printf '%s %s HTTP/1.0\r\nHost: recovery-control\r\nAuthorization: Bearer synthetic-sandbox-%s-token\r\n' \
      "$method" "/v1/recovery-control$path" "$who"
    if [ -n "$body" ]; then
      printf 'Content-Type: application/json\r\nContent-Length: %s\r\n\r\n%s' "${#body}" "$body"
    else
      printf '\r\n'
    fi
  } | dr_compose exec -T wallet nc -w 15 recovery-control 8080 | tr -d '\r'
}

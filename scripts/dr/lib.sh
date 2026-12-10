#!/bin/sh
# Shared helpers of the disaster-recovery scripts of the local sandbox. Sourced, never run.
# Nothing here holds a production key, a production credential or a production signing path: the
# credentials are the synthetic ones of the sandbox, and approvals are signed elsewhere.
#
# Which credential does what (threat model: docs/operations/disaster-recovery.md):
#   <service>_backup  pg_dump, and every read of a scratch copy. It can read and write nothing else.
#   <service>_ro      reads of a live database (the gate phase, the operation count).
#   dr_restore        creates scratch databases and restores a dump into them with SET ROLE to the owner role. It is
#                     no superuser, and it cannot drop or replace a live database.
#   sandbox_admin     break-glass only: the swap of a live database (DROP, RENAME, CONNECT grants), the sandbox
#                     only. It is also a superuser, so it can do anything; no script here limits it.
# The local connections of the sandbox image are trusted (pg_hba), so these scripts exercise the PRIVILEGES of the
# roles and not their passwords.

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

DR_RESTORE_ROLE=${DR_RESTORE_ROLE:-dr_restore}

# Break-glass: the superuser of the sandbox. Used only for the swap of a live database and for nothing that a
# narrower role can do.
dr_psql() {
  database=$1
  shift
  dr_compose exec -T postgres psql -v ON_ERROR_STOP=1 -At -U sandbox_admin -d "$database" "$@" | tr -d '\r'
}

# As a named, non-superuser role. Unlike a pipeline, it fails when psql fails: a refused read is never an empty answer.
# usage: dr_psql_as <role> <database> <psql arguments>
dr_psql_as() {
  role=$1
  database=$2
  shift 2
  answer=$(dr_compose exec -T postgres psql -v ON_ERROR_STOP=1 -At -U "$role" -d "$database" "$@") || return 1
  [ -z "$answer" ] || printf '%s\n' "$answer" | tr -d '\r'
}

# A read of a scratch copy, as the backup role of its service.
# usage: dr_scratch_psql <service> <prefix> <psql arguments>
dr_scratch_psql() {
  service=$1
  prefix=$2
  shift 2
  dr_psql_as "${service}_backup" "${prefix}_$service" "$@"
}

# Drops a database that the restore role created. The restore role is no owner, so it becomes the owner role of that
# service for the statement, which its SET-only membership allows. It cannot use FORCE, which needs the right to end
# the sessions of other roles, so it waits for the last session of a read to end. A database that stays in use is an
# error, and so is any other refusal.
# usage: dr_drop_database <service> <database>
dr_drop_database() {
  tries=0
  until answer=$(dr_compose exec -T postgres psql -v ON_ERROR_STOP=1 -At -U "$DR_RESTORE_ROLE" -d postgres     -c "SET ROLE ${1}_owner" -c "DROP DATABASE IF EXISTS $2" 2>&1); do
    tries=$((tries + 1))
    if [ "$tries" -ge 20 ]; then
      echo "$answer" >&2
      return 1
    fi
    sleep 1
  done
}

# The privileges on a database that live outside a single-database dump and so are applied again after a restore.
# usage: dr_connect_grants <service> <database name>      (run as the superuser: it is part of the swap)
dr_connect_grants() {
  dr_psql postgres -c "REVOKE CONNECT, TEMPORARY ON DATABASE $2 FROM PUBLIC" \
    -c "GRANT CONNECT ON DATABASE $2 TO ${1}_app, ${1}_gate, ${1}_backup, ${1}_ro" >/dev/null
}

# What a restored database must show again, read as the backup role of the service from the scratch copy
# <prefix>_<service>: the rows of every table (count and an order-independent digest, the
# migration history included), the definition of every function, the definition of every trigger, the privileges on
# every table and sequence, and the position of every sequence. It is not a proof that nothing else differs.
dr_fingerprint() {
  tables=$(dr_scratch_psql "$2" "$1" -c "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY 1") \
    || dr_fail "the tables of $1_$2 could not be listed"
  [ -n "$tables" ] || dr_fail "$1_$2 has no tables"
  for table in $tables; do
    dr_scratch_psql "$2" "$1" -c "SELECT '$table', count(*),
      coalesce(md5(string_agg(md5(t::text), '' ORDER BY md5(t::text))), '-') FROM \"$table\" t" \
      || dr_fail "the table $table of $1_$2 could not be read"
  done
  dr_scratch_psql "$2" "$1" -c "SELECT 'functions', count(*),
    coalesce(md5(string_agg(pg_get_functiondef(p.oid), '' ORDER BY p.proname, p.oid::regprocedure::text)), '-')
    FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace AND p.prokind = 'f'" \
    || dr_fail "the functions of $1_$2 could not be read"
  dr_scratch_psql "$2" "$1" -c "SELECT 'triggers', count(*),
    coalesce(md5(string_agg(pg_get_triggerdef(t.oid), '' ORDER BY t.tgrelid::regclass::text, t.tgname)), '-')
    FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid
    WHERE NOT t.tgisinternal AND c.relnamespace = 'public'::regnamespace" \
    || dr_fail "the triggers of $1_$2 could not be read"
  dr_scratch_psql "$2" "$1" -c "SELECT 'privileges', count(*),
    coalesce(md5(string_agg(c.relname || ':' || coalesce(c.relacl::text, ''), '' ORDER BY c.relname)), '-')
    FROM pg_class c WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r', 'S')" \
    || dr_fail "the privileges of $1_$2 could not be read"
  dr_scratch_psql "$2" "$1" -c "SELECT 'sequences', count(*),
    coalesce(md5(string_agg(sequencename || ':' || coalesce(last_value::text, '-'), '' ORDER BY sequencename)), '-')
    FROM pg_sequences WHERE schemaname = 'public'" \
    || dr_fail "the sequences of $1_$2 could not be read"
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
# The copy is made by the restore role and read by the backup role, so it also shows that the restored privileges let
# the backup role read every table.
dr_scratch_report() {
  prefix=$1
  db=$2
  file=$3
  scratch="${prefix}_$db"
  R_FILE=$(dr_sha256 < "$file")
  dr_drop_database "$db" "$scratch" || dr_fail "the scratch database $scratch could not be dropped"
  dr_psql_as "$DR_RESTORE_ROLE" postgres -c "CREATE DATABASE $scratch OWNER ${db}_owner" >/dev/null
  dr_compose cp "$file" "postgres:/tmp/dr_$scratch.dump" >/dev/null
  # --role: every object is created by the owner role of the service, as in the original, so that ownership and the
  # grants of the owner are restored as they were. No superuser is needed.
  dr_compose exec -T postgres pg_restore -U "$DR_RESTORE_ROLE" --role="${db}_owner" --exit-on-error --dbname="$scratch" "/tmp/dr_$scratch.dump"
  dr_compose exec -T postgres rm -f "/tmp/dr_$scratch.dump"
  R_FLYWAY=$(dr_scratch_psql "$db" "$prefix" -c "SELECT max(version::int) FROM flyway_schema_history WHERE success")
  gate=$(dr_scratch_psql "$db" "$prefix" -c "SELECT epoch || ' ' || phase FROM recovery_gate")
  R_GATE_EPOCH=${gate% *}
  R_GATE_PHASE=${gate#* }
  R_WATERMARK=$(dr_scratch_psql "$db" "$prefix" -c "SELECT last_value FROM recovery_watermark")
  # Not a pipeline: a refused read stops the run and never becomes a fingerprint of less.
  fingerprint=$(dr_fingerprint "$prefix" "$db") || dr_fail "the fingerprint of $scratch could not be read"
  R_TABLES=$(printf '%s\n' "$fingerprint" | dr_sha256)
  R_LINE="$db flyway=$R_FLYWAY gate=$gate watermark=$R_WATERMARK file=$R_FILE tables=$R_TABLES"
}

dr_drop_scratch() {
  for db in $DR_ORDER; do
    dr_drop_database "$db" "${1}_$db" 2>/dev/null || :
  done
}

# Consistency, offline: no cross-database SQL. Operation identifiers are exported from the scratch copies of one
# prefix and compared as files. It appends its two lines to the report and sets C_UNCOVERED, C_OBLIGATIONS and
# C_OBLIGATIONS_DIGEST.
# usage: dr_consistency <prefix> <work directory> <report file>
dr_consistency() {
  p=$1
  w=$2
  # Each read goes to a file first: a refused read must stop the run and never look like an empty list.
  dr_scratch_psql ledger "$p" -c "SELECT DISTINCT operation_id FROM journal" > "$w/ledger.raw" || dr_fail "the ledger ids could not be read"
  dr_scratch_psql wallet "$p" -c "SELECT DISTINCT operation_id FROM operation_claim" > "$w/wallet.raw" || dr_fail "the wallet ids could not be read"
  dr_scratch_psql transactions "$p" -c "SELECT id FROM money_operation" > "$w/transactions.raw" || dr_fail "the transactions ids could not be read"
  dr_scratch_psql transactions "$p" -c "SELECT DISTINCT o.id FROM money_operation o JOIN step_receipt r ON r.operation_id = o.id
    WHERE r.step IN ('LEDGER_POST', 'LEDGER_REVERSE')" > "$w/transactions.ledger.raw" || dr_fail "the transactions ledger steps could not be read"
  sort -u "$w/ledger.raw" > "$w/ledger.ids"
  sort -u "$w/wallet.raw" > "$w/wallet.ids"
  sort -u "$w/transactions.raw" > "$w/transactions.ids"
  sort -u "$w/transactions.ledger.raw" > "$w/transactions.ledger.ids"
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

# The scopes of a backup set (ADR-022, option 2). The statements are those of scripts/dr/scopes.sql, one section per
# database. This is code that the backup job and the verifier SHARE: what makes the verifier independent is the
# procedure (another credential, its own scratch copies restored from the dumps), not different code.
# usage: dr_scope_query <service>
dr_scope_query() {
  awk -v section="$1" '/^-- scope-source: / { on = ($3 == section); next } on' scripts/dr/scopes.sql
}

# Reads the scopes of the ledger, wallet and transactions scratch copies of one prefix, as the backup role of each. It
# writes <work>/scopes.<service> (sorted, distinct) and <work>/scopes.all (their union), and sets S_REPORT (the lines
# of the verification report), S_JSON (the expectedScopes object of the manifest) and S_COUNT. A refused read, a value
# that is not a lowercase tenant.book and more than DR_MAX_SCOPES scopes stop the run: a partial list is never a list.
# usage: dr_scopes <prefix> <work directory>
DR_MAX_SCOPES=200
# Every variable here is prefixed sc_, because a function of this shell shares its variables with the script that sources
# it, and the verifier keeps the digest of its manifest in one called digest.
dr_scopes() {
  sc_prefix=$1
  sc_work=$2
  S_REPORT=""
  sc_sources=""
  sc_separator=""
  for sc_service in ledger wallet transactions; do
    sc_query=$(dr_scope_query "$sc_service")
    [ -n "$sc_query" ] || dr_fail "scripts/dr/scopes.sql has no query for $sc_service"
    dr_scratch_psql "$sc_service" "$sc_prefix" -c "$sc_query" > "$sc_work/scopes.$sc_service.raw" || dr_fail "the scopes of $sc_service could not be read"
    LC_ALL=C sort -u "$sc_work/scopes.$sc_service.raw" > "$sc_work/scopes.$sc_service"
    if grep -qvE '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}[.][0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' "$sc_work/scopes.$sc_service"; then
      dr_fail "the scopes of $sc_service hold a value that is not a lowercase tenant.book"
    fi
    sc_count=$(wc -l < "$sc_work/scopes.$sc_service" | tr -d ' ')
    [ "$sc_count" -le "$DR_MAX_SCOPES" ] || dr_fail "$sc_service holds $sc_count scopes; the provisional limit of a manifest is $DR_MAX_SCOPES"
    sc_digest=$(dr_sha256 < "$sc_work/scopes.$sc_service")
    S_REPORT="${S_REPORT}scope source $sc_service: $sc_count $sc_digest
"
    sc_sources="$sc_sources$sc_separator{\"name\":\"$sc_service\",\"count\":$sc_count,\"digest\":\"$sc_digest\"}"
    sc_separator=","
  done
  LC_ALL=C sort -u "$sc_work/scopes.ledger" "$sc_work/scopes.wallet" "$sc_work/scopes.transactions" > "$sc_work/scopes.all"
  S_COUNT=$(wc -l < "$sc_work/scopes.all" | tr -d ' ')
  [ "$S_COUNT" -le "$DR_MAX_SCOPES" ] || dr_fail "the set holds $S_COUNT scopes; the provisional limit of a manifest is $DR_MAX_SCOPES"
  sc_all=$(dr_sha256 < "$sc_work/scopes.all")
  S_REPORT="${S_REPORT}expected scopes: $S_COUNT $sc_all"
  sc_list=$(sed 's/.*/"&"/' "$sc_work/scopes.all" | tr '\n' ',' | sed 's/,$//')
  S_JSON="{\"derivation\":\"distinct-tenant-book/1\",\"sources\":[$sc_sources],\"scopes\":[$sc_list],\"digest\":\"$sc_all\"}"
}

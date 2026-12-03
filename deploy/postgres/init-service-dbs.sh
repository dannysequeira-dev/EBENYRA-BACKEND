#!/bin/sh
# Provisions one private database per service in a sandbox or test cluster. An entry of
# EBENYRA_SERVICES is <name>, for the database db_<name>, or <role prefix>:<database suffix>.
# <name>_owner runs migrations; <name>_app is the least-privilege runtime role.
# PUBLIC loses CONNECT so no service role can reach another service database, and neither PUBLIC nor
# the runtime role may create temporary tables, which could shadow the tables that the fence reads.
# EBENYRA_APP_TRANSACTION_TIMEOUT, when set, becomes transaction_timeout of every runtime role: the
# recovery fence relies on no transaction of a financial service outlasting it, and the services
# also state it on their own connections. A role that can reset it can still defeat the bound.
# Passwords are synthetic, local-only values. Never reuse them outside this sandbox.
set -eu
timeout=${EBENYRA_APP_TRANSACTION_TIMEOUT:-}
case "$timeout" in
  "" | [0-9]*s | [0-9]*ms | [0-9]*min) ;;
  *) echo "EBENYRA_APP_TRANSACTION_TIMEOUT must look like 5s" >&2; exit 1 ;;
esac
for entry in ${EBENYRA_SERVICES:?}; do
  svc=${entry%%:*}
  db="db_${entry#*:}"
  psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres <<SQL
CREATE ROLE ${svc}_owner LOGIN PASSWORD '${svc}-owner-synthetic';
CREATE ROLE ${svc}_app LOGIN PASSWORD '${svc}-app-synthetic';
CREATE DATABASE ${db} OWNER ${svc}_owner;
REVOKE CONNECT, TEMPORARY ON DATABASE ${db} FROM PUBLIC;
GRANT CONNECT ON DATABASE ${db} TO ${svc}_app;
REVOKE TEMPORARY ON DATABASE ${db} FROM ${svc}_app;
SQL
  if [ -n "$timeout" ]; then
    psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres -c "ALTER ROLE ${svc}_app SET transaction_timeout = '${timeout}'"
  fi
  psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "${db}" <<SQL
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO ${svc}_owner;
GRANT USAGE ON SCHEMA public TO ${svc}_app;
SQL
done

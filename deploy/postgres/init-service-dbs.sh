#!/bin/sh
# Provisions one private database per service in a sandbox or test cluster. An entry of
# EBENYRA_SERVICES is <name>, for the database db_<name>, or <role prefix>:<database suffix>.
# Roles of an entry, none of them a superuser and none with CREATEDB, CREATEROLE or REPLICATION:
#   <name>_owner   runs migrations and owns the objects (the only role that may change a schema)
#   <name>_app     the least-privilege runtime role (money tables; it can read the recovery gate but not write it)
#   <name>_gate    the only runtime role that moves the recovery gate; it is created for the prefixes named in
#                  EBENYRA_GATE_SERVICES, which the services reach through a separate connection pool
#   <name>_backup  CONNECT and SELECT, for pg_dump; it can write nothing
#   <name>_ro      CONNECT and SELECT, for read-only operational access
# EBENYRA_RESTORE_ROLE, when set, names one cluster-level role with CREATEDB that restores dumps into scratch
# databases. It may SET ROLE to each owner role and inherits nothing from them. It cannot replace a live database:
# that stays a superuser break-glass step (docs/operations/disaster-recovery.md, threat model).
# The grants on tables, sequences and the gate belong to the migrations, run by the owner role; this script only
# creates roles, databases and the database and schema privileges that live outside a single-database dump.
# PUBLIC loses CONNECT so no service role can reach another service database, and neither PUBLIC nor
# any role below may create temporary tables, which could shadow the tables that the fence reads.
# EBENYRA_APP_TRANSACTION_TIMEOUT, when set, becomes transaction_timeout of every runtime role (app and gate): the
# recovery fence relies on no transaction of a financial service outlasting it, and the services
# also state it on their own connections. A role that can reset it can still defeat the bound.
# Passwords are synthetic, local-only values for a sandbox. Never reuse them outside it.
set -eu
timeout=${EBENYRA_APP_TRANSACTION_TIMEOUT:-}
case "$timeout" in
  "" | [0-9]*s | [0-9]*ms | [0-9]*min) ;;
  *) echo "EBENYRA_APP_TRANSACTION_TIMEOUT must look like 5s" >&2; exit 1 ;;
esac
gate_services=${EBENYRA_GATE_SERVICES:-}
restore_role=${EBENYRA_RESTORE_ROLE:-}
case "$restore_role" in
  *[!a-z_]*) echo "EBENYRA_RESTORE_ROLE may hold only lower case letters and '_'" >&2; exit 1 ;;
esac
# dr_restore becomes dr-restore-synthetic, like every other synthetic password of the sandbox.
restore_secret=$(printf '%s' "$restore_role" | tr '_' '-')
if [ -n "$restore_role" ]; then
  psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres <<SQL
CREATE ROLE ${restore_role} LOGIN CREATEDB PASSWORD '${restore_secret}-synthetic';
SQL
fi
for entry in ${EBENYRA_SERVICES:?}; do
  svc=${entry%%:*}
  db="db_${entry#*:}"
  has_gate=no
  for gated in $gate_services; do
    [ "$gated" = "$svc" ] && has_gate=yes
  done
  psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres <<SQL
CREATE ROLE ${svc}_owner LOGIN PASSWORD '${svc}-owner-synthetic';
CREATE ROLE ${svc}_app LOGIN PASSWORD '${svc}-app-synthetic';
CREATE ROLE ${svc}_backup LOGIN PASSWORD '${svc}-backup-synthetic';
CREATE ROLE ${svc}_ro LOGIN PASSWORD '${svc}-ro-synthetic';
CREATE DATABASE ${db} OWNER ${svc}_owner;
REVOKE CONNECT, TEMPORARY ON DATABASE ${db} FROM PUBLIC;
GRANT CONNECT ON DATABASE ${db} TO ${svc}_app, ${svc}_backup, ${svc}_ro;
REVOKE TEMPORARY ON DATABASE ${db} FROM ${svc}_app;
ALTER ROLE ${svc}_ro SET default_transaction_read_only = on;
SQL
  schema_roles="${svc}_app, ${svc}_backup, ${svc}_ro"
  if [ "$has_gate" = yes ]; then
    psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres <<SQL
CREATE ROLE ${svc}_gate LOGIN PASSWORD '${svc}-gate-synthetic';
GRANT CONNECT ON DATABASE ${db} TO ${svc}_gate;
SQL
    schema_roles="${schema_roles}, ${svc}_gate"
  fi
  if [ -n "$restore_role" ]; then
    # SET only: the restore role can become the owner for the length of a restore, it never is the owner.
    psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres \
      -c "GRANT ${svc}_owner TO ${restore_role} WITH INHERIT FALSE, SET TRUE"
  fi
  if [ -n "$timeout" ]; then
    psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres -c "ALTER ROLE ${svc}_app SET transaction_timeout = '${timeout}'"
    if [ "$has_gate" = yes ]; then
      psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres -c "ALTER ROLE ${svc}_gate SET transaction_timeout = '${timeout}'"
    fi
  fi
  psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "${db}" <<SQL
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO ${svc}_owner;
GRANT USAGE ON SCHEMA public TO ${schema_roles};
SQL
done

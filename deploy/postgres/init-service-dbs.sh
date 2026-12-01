#!/bin/sh
# Provisions one private database per service in a sandbox or test cluster. An entry of
# EBENYRA_SERVICES is <name>, for the database db_<name>, or <role prefix>:<database suffix>.
# <name>_owner runs migrations; <name>_app is the least-privilege runtime role.
# PUBLIC loses CONNECT so no service role can reach another service database.
# Passwords are synthetic, local-only values. Never reuse them outside this sandbox.
set -eu
for entry in ${EBENYRA_SERVICES:?}; do
  svc=${entry%%:*}
  db="db_${entry#*:}"
  psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres <<SQL
CREATE ROLE ${svc}_owner LOGIN PASSWORD '${svc}-owner-synthetic';
CREATE ROLE ${svc}_app LOGIN PASSWORD '${svc}-app-synthetic';
CREATE DATABASE ${db} OWNER ${svc}_owner;
REVOKE CONNECT, TEMPORARY ON DATABASE ${db} FROM PUBLIC;
GRANT CONNECT ON DATABASE ${db} TO ${svc}_app;
SQL
  psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "${db}" <<SQL
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO ${svc}_owner;
GRANT USAGE ON SCHEMA public TO ${svc}_app;
SQL
done

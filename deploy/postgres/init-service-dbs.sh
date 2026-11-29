#!/bin/sh
# Provisions one private database per service in the SHARED SANDBOX cluster.
# <svc>_owner runs migrations; <svc>_app is the least-privilege runtime role.
# PUBLIC loses CONNECT so no service role can reach another service database.
# Passwords are synthetic, local-only values. Never reuse them outside this sandbox.
set -eu
for svc in ${EBENYRA_SERVICES:?}; do
  psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres <<SQL
CREATE ROLE ${svc}_owner LOGIN PASSWORD '${svc}-owner-synthetic';
CREATE ROLE ${svc}_app LOGIN PASSWORD '${svc}-app-synthetic';
CREATE DATABASE db_${svc} OWNER ${svc}_owner;
REVOKE CONNECT, TEMPORARY ON DATABASE db_${svc} FROM PUBLIC;
GRANT CONNECT ON DATABASE db_${svc} TO ${svc}_app;
SQL
  psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "db_${svc}" <<SQL
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO ${svc}_owner;
GRANT USAGE ON SCHEMA public TO ${svc}_app;
SQL
done

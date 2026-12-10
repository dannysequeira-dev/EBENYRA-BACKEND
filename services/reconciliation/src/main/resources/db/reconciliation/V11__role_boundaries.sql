-- Role boundaries of the database of reconciliation (ADR-020, threat model of docs/operations/disaster-recovery.md).
--
-- 1. The runtime role reconciliation_app no longer moves the recovery gate. It cannot update the gate row and cannot insert a
--    gate event: that is the work of the role reconciliation_gate, which the service reaches through a pool of its own. The
--    runtime role keeps SELECT on both tables (admission reads the gate) and the one column that PostgreSQL requires
--    for a row lock: SELECT ... FOR SHARE of the gate row, which admission takes, needs UPDATE on at least one column
--    of the table. That column is the key, which no statement can change, and a trigger refuses any update of the
--    gate by a role that cannot update its real columns, so the grant is a lock and not a write.
-- 2. The role reconciliation_gate may read the gate and write the gate and its events, and has no right on any other table.
-- 3. reconciliation_backup (pg_dump) and reconciliation_ro (read-only operations) may read every table and sequence, today and for
--    objects that this owner creates later, and may write nothing.
-- The roles belong to the cluster, not to this database, and are created by deploy/postgres/init-service-dbs.sh. The
-- revocations below always run. A grant to a role that does not exist in an environment is skipped with a notice, so
-- that the migration can run in a cluster that provisions fewer roles; a service refuses to start without its gate
-- role, so a missing gate role fails closed and never opens a path.

REVOKE UPDATE (epoch, phase, authorization_digest, control_head, changed_at) ON recovery_gate FROM reconciliation_app;
REVOKE INSERT ON recovery_gate_event FROM reconciliation_app;
GRANT UPDATE (singleton) ON recovery_gate TO reconciliation_app;

-- A role that cannot update the real columns of the gate cannot update the row at all, whatever the grants of the
-- column that exists for the row lock say. The check asks the catalog about the role that runs the statement.
CREATE FUNCTION recovery_require_gate_writer() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT has_column_privilege(current_user, TG_RELID, 'epoch', 'UPDATE') THEN
        RAISE EXCEPTION 'only the gate role changes the recovery gate, not %', current_user;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER recovery_gate_writer_only BEFORE UPDATE ON recovery_gate
    FOR EACH ROW EXECUTE FUNCTION recovery_require_gate_writer();

-- The function resolves every name in the schema of the service first and never in a temporary schema. It states
-- this itself, because a later replacement of a function clears its settings.
DO $$
BEGIN
    EXECUTE format('ALTER FUNCTION recovery_require_gate_writer() SET search_path = %I, pg_temp', current_schema());
END $$;

DO $$
DECLARE
    reader text;
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'reconciliation_gate') THEN
        GRANT SELECT, UPDATE (epoch, phase, authorization_digest, control_head, changed_at) ON recovery_gate TO reconciliation_gate;
        GRANT SELECT, INSERT ON recovery_gate_event TO reconciliation_gate;
    ELSE
        RAISE NOTICE 'the role reconciliation_gate does not exist: nothing may move the gate of this database until it does';
    END IF;
    FOREACH reader IN ARRAY ARRAY['reconciliation_backup', 'reconciliation_ro'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = reader) THEN
            EXECUTE format('GRANT SELECT ON ALL TABLES IN SCHEMA %I TO %I', current_schema(), reader);
            EXECUTE format('ALTER DEFAULT PRIVILEGES IN SCHEMA %I GRANT SELECT ON TABLES TO %I', current_schema(), reader);
        ELSE
            RAISE NOTICE 'the role % does not exist: it reads nothing in this database', reader;
        END IF;
    END LOOP;
    -- Sequences are read by pg_dump only. The read-only role has no use for them.
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'reconciliation_backup') THEN
        EXECUTE format('GRANT SELECT ON ALL SEQUENCES IN SCHEMA %I TO reconciliation_backup', current_schema());
        EXECUTE format('ALTER DEFAULT PRIVILEGES IN SCHEMA %I GRANT SELECT ON SEQUENCES TO reconciliation_backup', current_schema());
    END IF;
END $$;

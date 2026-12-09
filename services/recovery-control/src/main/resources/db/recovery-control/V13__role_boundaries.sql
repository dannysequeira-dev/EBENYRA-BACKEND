-- Role boundaries of the database of the control plane (ADR-020, threat model of docs/operations/disaster-recovery.md).
--
-- control_backup (pg_dump) and control_ro (read-only operations) may read every table and sequence, today and for
-- objects that this owner creates later, and may write nothing. They are created by deploy/postgres/init-service-dbs.sh
-- like control_owner and control_app; a grant to a role that does not exist in an environment is skipped with a notice.
--
-- The control plane has no separate gate role, on purpose. The financial services move a local gate row, which
-- nothing else in their transactions needs, so a pool of its own can hold that single right. The control plane moves
-- its state (control_head) in the same transaction that appends to control_log and writes the evidence of the
-- command, so a second pool cannot hold the right without splitting that transaction. What protects the state here
-- is the column-level grants of V1, V3, V5, V7 and V8 and the triggers that refuse a transition that is not allowed;
-- the runtime role cannot rewrite the log, truncate, or alter anything.

DO $$
DECLARE
    reader text;
BEGIN
    FOREACH reader IN ARRAY ARRAY['control_backup', 'control_ro'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = reader) THEN
            EXECUTE format('GRANT SELECT ON ALL TABLES IN SCHEMA %I TO %I', current_schema(), reader);
            EXECUTE format('ALTER DEFAULT PRIVILEGES IN SCHEMA %I GRANT SELECT ON TABLES TO %I', current_schema(), reader);
        ELSE
            RAISE NOTICE 'the role % does not exist: it reads nothing in this database', reader;
        END IF;
    END LOOP;
    -- Sequences are read by pg_dump only. The read-only role has no use for them.
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'control_backup') THEN
        EXECUTE format('GRANT SELECT ON ALL SEQUENCES IN SCHEMA %I TO control_backup', current_schema());
        EXECUTE format('ALTER DEFAULT PRIVILEGES IN SCHEMA %I GRANT SELECT ON SEQUENCES TO control_backup', current_schema());
    END IF;
END $$;

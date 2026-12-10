-- Scheduled routine reconciliation: the durable record of sweeps.
--
-- A sweep is one pass of the schedule over the scopes that the deployment lists. One sweep runs at a time across every
-- instance: a unique partial index admits one RUNNING row, and a row lease with a fencing token (the identity column
-- `sequence`) lets only the holder write. An advisory lock would do neither after a failover or a lost connection.
-- The clock of the lease is the clock of the database.
--
-- What a sweep records is bookkeeping about a schedule, not a financial fact: it holds no money, no balance and no
-- evidence for the control plane, and the runs that it starts are the ordinary runs of reconciliation_run, which stay
-- admitted by the recovery gate as before. These tables are therefore not behind the admission trigger: a stopping
-- instance must be able to say that its sweep was interrupted while the gate is closed. The tables are append only in
-- the sense that matters: a sweep row changes only while RUNNING and only in its status, lease and finish time, a
-- finished sweep never changes, and an outcome row is never changed or deleted.

CREATE TABLE reconciliation_sweep (
    id               uuid PRIMARY KEY,
    sequence         bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
    status           text NOT NULL CHECK (status IN ('RUNNING', 'COMPLETE', 'PARTIAL', 'INTERRUPTED', 'ABANDONED')),
    owner_instance   text NOT NULL CHECK (length(owner_instance) BETWEEN 1 AND 200),
    scopes_digest    char(64) NOT NULL CHECK (scopes_digest ~ '^[0-9a-f]{64}$'),
    scope_count      integer NOT NULL CHECK (scope_count BETWEEN 1 AND 200),
    started_at       timestamptz NOT NULL DEFAULT now(),
    lease_expires_at timestamptz NOT NULL,
    finished_at      timestamptz,
    CHECK ((status = 'RUNNING') = (finished_at IS NULL))
);

-- One running sweep at a time, whoever starts it.
CREATE UNIQUE INDEX reconciliation_sweep_one_running ON reconciliation_sweep ((true)) WHERE status = 'RUNNING';

CREATE TABLE reconciliation_sweep_scope (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sweep_id       uuid NOT NULL REFERENCES reconciliation_sweep (id),
    sweep_sequence bigint NOT NULL,
    tenant_id      uuid NOT NULL,
    book_id        uuid NOT NULL,
    attempts       integer NOT NULL CHECK (attempts BETWEEN 1 AND 10),
    outcome        text NOT NULL CHECK (outcome IN
        ('PASSED', 'DISCREPANCIES', 'INCONCLUSIVE', 'RUN_FAILED', 'ERROR', 'TIMED_OUT', 'FENCED')),
    run_id         uuid REFERENCES reconciliation_run (id),
    detail         text CHECK (length(detail) <= 200),
    recorded_at    timestamptz NOT NULL DEFAULT now(),
    -- An outcome that says a run ended names the run; one that says none did names none.
    CHECK ((outcome IN ('PASSED', 'DISCREPANCIES', 'INCONCLUSIVE', 'RUN_FAILED')) = (run_id IS NOT NULL)),
    UNIQUE (sweep_id, tenant_id, book_id)
);

CREATE FUNCTION sweep_guard_update() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status <> 'RUNNING' THEN
        RAISE EXCEPTION 'append-only: a finished sweep never changes';
    END IF;
    IF NEW.id <> OLD.id OR NEW.sequence <> OLD.sequence OR NEW.owner_instance <> OLD.owner_instance
        OR NEW.scopes_digest <> OLD.scopes_digest OR NEW.scope_count <> OLD.scope_count
        OR NEW.started_at <> OLD.started_at THEN
        RAISE EXCEPTION 'append-only: a running sweep changes only its status, lease and finish time';
    END IF;
    RETURN NEW;
END $$;

CREATE FUNCTION sweep_reject_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'append-only: % of % is refused', TG_OP, TG_TABLE_NAME;
END $$;

-- An outcome belongs to the sweep that it names, with the fencing sequence that sweep holds, and only while it runs.
CREATE FUNCTION sweep_scope_check() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    holder reconciliation_sweep%ROWTYPE;
BEGIN
    SELECT * INTO holder FROM reconciliation_sweep WHERE id = NEW.sweep_id;
    IF NOT FOUND OR holder.status <> 'RUNNING' OR holder.sequence <> NEW.sweep_sequence THEN
        RAISE EXCEPTION 'an outcome is recorded only by the holder of a running sweep';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER reconciliation_sweep_guard BEFORE UPDATE ON reconciliation_sweep
    FOR EACH ROW EXECUTE FUNCTION sweep_guard_update();
CREATE TRIGGER reconciliation_sweep_keep BEFORE DELETE ON reconciliation_sweep
    FOR EACH ROW EXECUTE FUNCTION sweep_reject_mutation();
CREATE TRIGGER reconciliation_sweep_no_truncate BEFORE TRUNCATE ON reconciliation_sweep
    FOR EACH STATEMENT EXECUTE FUNCTION sweep_reject_mutation();
CREATE TRIGGER reconciliation_sweep_scope_holder BEFORE INSERT ON reconciliation_sweep_scope
    FOR EACH ROW EXECUTE FUNCTION sweep_scope_check();
CREATE TRIGGER reconciliation_sweep_scope_append_only BEFORE UPDATE OR DELETE ON reconciliation_sweep_scope
    FOR EACH ROW EXECUTE FUNCTION sweep_reject_mutation();
CREATE TRIGGER reconciliation_sweep_scope_no_truncate BEFORE TRUNCATE ON reconciliation_sweep_scope
    FOR EACH STATEMENT EXECUTE FUNCTION sweep_reject_mutation();

-- Every name in these functions resolves in the schema of the service first and never in a temporary schema.
DO $$
DECLARE
    routine text;
BEGIN
    FOREACH routine IN ARRAY ARRAY['sweep_guard_update', 'sweep_reject_mutation', 'sweep_scope_check']
    LOOP
        EXECUTE format('ALTER FUNCTION %I() SET search_path = %I, pg_temp', routine, current_schema());
    END LOOP;
END $$;

-- The runtime role starts a sweep, renews its lease and finishes it, and appends outcomes. It cannot change anything else
-- of a sweep, and it cannot change or remove an outcome.
GRANT SELECT, INSERT ON reconciliation_sweep, reconciliation_sweep_scope TO reconciliation_app;
GRANT UPDATE (status, lease_expires_at, finished_at) ON reconciliation_sweep TO reconciliation_app;

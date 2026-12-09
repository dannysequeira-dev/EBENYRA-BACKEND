-- Review finding L7, again: the findings of a committed run are final, without a SECURITY DEFINER function.
--
-- V9 refused a finding for a committed run by reading the system column xmin of the run row from a function that ran
-- with the rights of its owner. The owner decision is not to make SECURITY DEFINER a general pattern, and to prefer a
-- mechanism that relies on neither a tuple's xmin nor elevated privileges. This migration replaces it.
--
-- Design. A run row states how many findings it has (finding_count). Every finding of the run takes one slot of the
-- run, numbered 1 to finding_count, and a slot is used once (UNIQUE). The deferred trigger of V7 already requires,
-- when the transaction that keeps the run commits, that the run has exactly finding_count findings. With the slots,
-- that means that every slot of a committed run is taken:
--
--   * a finding that arrives after the run is committed has a slot between 1 and finding_count, which is taken (the
--     unique constraint refuses it with 23505), or a slot outside the range (the trigger refuses it);
--   * a finding of a run that this transaction cannot see is refused: only a run that is committed, or that this
--     transaction wrote, is visible to the trigger, and a finding is accepted for neither a run that another
--     transaction is still writing nor a run that does not exist. The trigger fails closed.
--
-- The trigger runs with the rights of the role that inserts the finding. It reads two columns that the runtime role
-- can always select (they are not the statement), writes nothing and fixes its search path.
--
-- Only a run/2 and a run/3 hold findings under a slot: both are stored with statement_version 2 (the version of
-- the row says that the run holds a ticket and states counters; whether it also states pending operations is whether
-- its pending columns are set, V10). A legacy run/1 is stored with statement_version 1 and is never kept again, so a
-- finding for one is refused.

DROP TRIGGER run_finding_with_its_run ON run_finding;
DROP FUNCTION guard_run_finding_insert();

ALTER TABLE run_finding ADD COLUMN ordinal integer;

-- Rows are evidence and never change, so the backfill lifts the guard for this statement and puts it back. The slots
-- are numbered in the order of the finding identifiers (the order that the statement lists them in, in code unit order).
ALTER TABLE run_finding DISABLE TRIGGER run_finding_append_only;
UPDATE run_finding AS finding
SET ordinal = numbered.ordinal
FROM (SELECT incident_id, run_key, finding_id,
             row_number() OVER (PARTITION BY incident_id, run_key ORDER BY finding_id COLLATE "C")::integer AS ordinal
      FROM run_finding) AS numbered
WHERE finding.incident_id = numbered.incident_id AND finding.run_key = numbered.run_key
  AND finding.finding_id = numbered.finding_id;
ALTER TABLE run_finding ENABLE TRIGGER run_finding_append_only;

-- A run whose recorded findings are not the findings that it states cannot be given slots that mean anything: the
-- migration stops here and nothing is changed.
DO $$
DECLARE
    bad record;
BEGIN
    SELECT run_row.incident_id, run_row.item_key, run_row.finding_count,
           (SELECT count(*) FROM run_finding f
            WHERE f.incident_id = run_row.incident_id AND f.run_key = run_row.item_key) AS recorded
    INTO bad
    FROM incident_evidence run_row
    WHERE run_row.kind = 'RUN'
      AND (SELECT count(*) FROM run_finding f
           WHERE f.incident_id = run_row.incident_id AND f.run_key = run_row.item_key) <> run_row.finding_count
    LIMIT 1;
    IF FOUND THEN
        RAISE EXCEPTION 'run % of incident % states % findings and % are recorded: the findings cannot be numbered',
            bad.item_key, bad.incident_id, bad.finding_count, bad.recorded;
    END IF;
END $$;

ALTER TABLE run_finding
    ALTER COLUMN ordinal SET NOT NULL,
    ADD CONSTRAINT run_finding_ordinal_positive CHECK (ordinal >= 1),
    ADD CONSTRAINT run_finding_slot UNIQUE (incident_id, run_key, ordinal);

-- Invoker rights, a fixed search path and every name qualified: nothing here depends on who owns the function.
-- The error codes are RF001 (the run is not visible), RF002 (the run holds no findings under a slot) and RF003 (the
-- slot is outside the findings that the run states).
CREATE FUNCTION guard_run_finding_slot() RETURNS trigger LANGUAGE plpgsql
    SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    run_version  integer;
    run_findings bigint;
BEGIN
    SELECT run_row.statement_version, run_row.finding_count INTO run_version, run_findings
    FROM public.incident_evidence AS run_row
    WHERE run_row.incident_id = NEW.incident_id AND run_row.kind = 'RUN' AND run_row.item_key = NEW.run_key;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'a finding is written with its run: the run % is not visible to this transaction', NEW.run_key
            USING ERRCODE = 'RF001';
    END IF;
    IF run_version IS DISTINCT FROM 2 THEN
        RAISE EXCEPTION 'the run % holds no findings under a slot', NEW.run_key USING ERRCODE = 'RF002';
    END IF;
    IF NEW.ordinal < 1 OR NEW.ordinal > run_findings THEN
        RAISE EXCEPTION 'the run % states % findings and has no slot %', NEW.run_key, run_findings, NEW.ordinal
            USING ERRCODE = 'RF003';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER run_finding_slot BEFORE INSERT ON run_finding
    FOR EACH ROW EXECUTE FUNCTION guard_run_finding_slot();

-- A trigger function is called by the trigger and by nobody else. Firing a trigger does not check the right to
-- execute its function, so removing the default right of PUBLIC changes nothing for the runtime role. A function
-- that a CHECK constraint or another function calls as the runtime role needs its own GRANT EXECUTE from now on.
REVOKE EXECUTE ON FUNCTION guard_run_finding_slot() FROM PUBLIC;
ALTER DEFAULT PRIVILEGES FOR ROLE control_owner REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC;

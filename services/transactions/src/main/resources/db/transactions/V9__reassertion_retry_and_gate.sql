-- Third review of the fence.
--
-- M4: the database gate is no wider than the application gate. A reassertion sends effects to the owners and
-- writes its own records; it never creates an operation or a reservation, so REASSERT may only update them.
-- A quarantine is admitted by the database only while the lease itself is in the reconciliation phase, as the
-- application already requires.
-- M2: a step that could not be answered is retried and is not an escalation. A pass states how many steps are
-- still to be retried and which scope it covered. An escalation that a later pass made unnecessary is
-- superseded by an appended resolution; nothing is deleted.
DROP TRIGGER money_operation_insert_admitted ON money_operation;
CREATE TRIGGER money_operation_insert_admitted AFTER INSERT ON money_operation
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'INTAKE');
DROP TRIGGER reservation_insert_admitted ON reservation;
CREATE TRIGGER reservation_insert_admitted AFTER INSERT ON reservation
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'INTAKE');

CREATE OR REPLACE FUNCTION recovery_assert_admitted() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    gate recovery_gate;
    want text := current_setting('ebenyra.admission', true);
    mode text;
BEGIN
    SELECT * INTO gate FROM recovery_gate WHERE singleton FOR SHARE;
    IF want IS NULL OR want = '' THEN
        RAISE EXCEPTION 'RECOVERY_NOT_ADMITTED: % of % has no admission', TG_OP, TG_TABLE_NAME;
    END IF;
    mode := split_part(want, ':', 2);
    IF split_part(want, ':', 1)::bigint <> gate.epoch THEN
        RAISE EXCEPTION 'RECOVERY_NOT_ADMITTED: admitted in epoch %, the gate is in epoch %',
            split_part(want, ':', 1), gate.epoch;
    END IF;
    IF NOT (mode = ANY (TG_ARGV)) THEN
        RAISE EXCEPTION 'RECOVERY_NOT_ADMITTED: mode % may not change %', mode, TG_TABLE_NAME;
    END IF;
    IF mode IN ('REGULAR', 'INTAKE') AND gate.phase <> 'OPEN' THEN
        RAISE EXCEPTION 'RECOVERY_IN_PROGRESS: the gate is %', gate.phase;
    END IF;
    IF mode = 'REASSERT' AND (gate.phase <> 'REASSERTING' OR split_part(want, ':', 3) <> 'REASSERTING') THEN
        RAISE EXCEPTION 'RECOVERY_IN_PROGRESS: the gate is % and the lease phase is %',
            gate.phase, split_part(want, ':', 3);
    END IF;
    IF mode = 'QUARANTINE' AND split_part(want, ':', 3) <> 'RECONCILING' THEN
        RAISE EXCEPTION 'RECOVERY_IN_PROGRESS: a quarantine needs the lease phase RECONCILING, it is %',
            split_part(want, ':', 3);
    END IF;
    RETURN NULL;
END $$;

ALTER TABLE restore_step DROP CONSTRAINT restore_step_outcome_check;
ALTER TABLE restore_step ADD CONSTRAINT restore_step_outcome_check
    CHECK (outcome IN ('APPLIED', 'ALREADY_APPLIED', 'RETRY', 'ESCALATED'));

ALTER TABLE restore_pass
    ADD COLUMN retrying bigint NOT NULL DEFAULT 0 CHECK (retrying >= 0),
    ADD COLUMN scope    text   NOT NULL DEFAULT 'ALL' CHECK (scope ~ '^(ALL|[A-Za-z0-9._+-]{1,80})$');

CREATE TABLE recovery_escalation_resolution (
    escalation_id text        PRIMARY KEY REFERENCES recovery_escalation (id),
    incident_id   uuid        NOT NULL,
    epoch         bigint      NOT NULL CHECK (epoch >= 1),
    pass          int         NOT NULL CHECK (pass >= 1),
    recorded_at   timestamptz NOT NULL DEFAULT now()
);
CREATE TRIGGER recovery_escalation_resolution_append_only BEFORE UPDATE OR DELETE ON recovery_escalation_resolution
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER recovery_escalation_resolution_admitted AFTER INSERT OR UPDATE ON recovery_escalation_resolution
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REASSERT');
CREATE TRIGGER recovery_escalation_resolution_no_truncate BEFORE TRUNCATE ON recovery_escalation_resolution
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_reject_mutation();
GRANT SELECT, INSERT ON recovery_escalation_resolution TO transactions_app;

-- Replacing a function clears its settings, so the search path is stated again.
DO $$
DECLARE
    target record;
BEGIN
    FOR target IN
        SELECT p.oid::regprocedure AS signature
        FROM pg_proc p
        WHERE p.pronamespace = to_regnamespace(current_schema()) AND p.proname LIKE 'recovery\_%'
    LOOP
        EXECUTE format('ALTER FUNCTION %s SET search_path = %I, pg_temp', target.signature, current_schema());
    END LOOP;
END $$;

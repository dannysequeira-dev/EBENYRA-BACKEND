-- Review of the fence (L4): reassertion is admitted by the database only in the real reassertion
-- phase. The gate row says REASSERTING also while the control plane is still RESTORING, so that the
-- services can acknowledge it. The transaction therefore also states the phase of its lease
-- ('<epoch>:<mode>:<lease phase>'), and a REASSERT write needs that phase to be REASSERTING.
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
    RETURN NULL;
END $$;

-- Review of the fence (M2): recording the outcome of a step states a fact about an operation that
-- exists. It never creates an operation or a reservation, so RECORD may only update them.
DROP TRIGGER money_operation_admitted ON money_operation;
DROP TRIGGER reservation_admitted ON reservation;
CREATE TRIGGER money_operation_insert_admitted AFTER INSERT ON money_operation
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'INTAKE', 'REASSERT');
CREATE TRIGGER money_operation_update_admitted AFTER UPDATE ON money_operation
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'INTAKE', 'RECORD', 'REASSERT');
CREATE TRIGGER reservation_insert_admitted AFTER INSERT ON reservation
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'INTAKE', 'REASSERT');
CREATE TRIGGER reservation_update_admitted AFTER UPDATE ON reservation
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'INTAKE', 'RECORD', 'REASSERT');

-- ADR-019 M6 and the legacy policy. A row created before derived identities keeps its random
-- identifier and a NULL version. It is never rewritten: recovery quarantines it or escalates it.
ALTER TABLE money_operation ADD COLUMN identity_version smallint CHECK (identity_version >= 1);

CREATE FUNCTION guard_operation_identity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.identity_version IS DISTINCT FROM 1 THEN
            RAISE EXCEPTION 'operation % must state identity version 1', NEW.id;
        END IF;
    ELSIF NEW.identity_version IS DISTINCT FROM OLD.identity_version THEN
        RAISE EXCEPTION 'the identity version of operation % is never rewritten', OLD.id;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER money_operation_identity BEFORE INSERT OR UPDATE ON money_operation
    FOR EACH ROW EXECUTE FUNCTION guard_operation_identity();

-- Progress of a reassertion is kept, so that an interrupted recovery resumes.
CREATE TABLE restore_step (
    id           bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    incident_id  uuid        NOT NULL,
    epoch        bigint      NOT NULL CHECK (epoch >= 1),
    pass         int         NOT NULL CHECK (pass >= 1),
    owner        text        NOT NULL CHECK (owner IN ('wallet', 'ledger')),
    operation_id uuid        NOT NULL,
    step         text        NOT NULL,
    outcome      text        NOT NULL CHECK (outcome IN ('APPLIED', 'ALREADY_APPLIED', 'ESCALATED')),
    recorded_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (incident_id, pass, owner, operation_id, step)
);

CREATE TABLE restore_pass (
    incident_id       uuid        NOT NULL,
    pass              int         NOT NULL CHECK (pass >= 1),
    epoch             bigint      NOT NULL CHECK (epoch >= 1),
    progressed        bigint      NOT NULL CHECK (progressed >= 0),
    escalations       bigint      NOT NULL CHECK (escalations >= 0),
    escalations_digest char(64)   NOT NULL CHECK (escalations_digest ~ '^[0-9a-f]{64}$'),
    recorded_at       timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (incident_id, pass)
);

-- Something that was refused or denied and that nothing repairs automatically.
CREATE TABLE recovery_escalation (
    id           text        PRIMARY KEY CHECK (id ~ '^[A-Za-z0-9._+-]{1,64}$'),
    incident_id  uuid        NOT NULL,
    epoch        bigint      NOT NULL CHECK (epoch >= 1),
    owner        text        NOT NULL CHECK (owner IN ('wallet', 'ledger')),
    operation_id uuid        NOT NULL,
    step         text        NOT NULL,
    reason       text        NOT NULL CHECK (reason ~ '^[A-Za-z0-9._+-]{1,64}$'),
    recorded_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (incident_id, owner, operation_id, step)
);

-- An operation or reservation that only its original intent may complete (ADR-019 M6).
CREATE TABLE recovery_quarantine (
    finding_id            text        PRIMARY KEY CHECK (finding_id ~ '^[A-Za-z0-9._+-]{1,64}$'),
    incident_id           uuid        NOT NULL,
    epoch                 bigint      NOT NULL CHECK (epoch >= 1),
    category              text        NOT NULL CHECK (category IN ('OPERATION', 'RESERVATION', 'LEGACY')),
    subject               uuid        NOT NULL,
    expected_operation_id uuid        NOT NULL,
    intent_hash           char(64)    NOT NULL CHECK (intent_hash ~ '^[0-9a-f]{64}$'),
    recorded_at           timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX recovery_quarantine_subject ON recovery_quarantine (category, subject);

CREATE TRIGGER restore_step_append_only BEFORE UPDATE OR DELETE ON restore_step
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER restore_pass_append_only BEFORE UPDATE OR DELETE ON restore_pass
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER recovery_escalation_append_only BEFORE UPDATE OR DELETE ON recovery_escalation
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER recovery_quarantine_append_only BEFORE UPDATE OR DELETE ON recovery_quarantine
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();

CREATE TRIGGER restore_step_admitted AFTER INSERT OR UPDATE ON restore_step
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REASSERT');
CREATE TRIGGER restore_pass_admitted AFTER INSERT OR UPDATE ON restore_pass
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REASSERT');
CREATE TRIGGER recovery_escalation_admitted AFTER INSERT OR UPDATE ON recovery_escalation
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REASSERT');
CREATE TRIGGER recovery_quarantine_admitted AFTER INSERT OR UPDATE ON recovery_quarantine
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('QUARANTINE');

GRANT SELECT, INSERT ON restore_step, restore_pass, recovery_escalation, recovery_quarantine TO transactions_app;

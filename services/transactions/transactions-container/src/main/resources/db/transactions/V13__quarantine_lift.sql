-- ADR-021: the governed lift of a quarantine.
--
-- A lift is an append-only record that closes a quarantine after a later complete recovery run showed that the
-- original finding is resolved. It changes the reported status of the quarantine (ACTIVE to LIFTED) and the release
-- gate accounting only. It never deletes or rewrites the quarantine, and it never lets another decision through:
-- the guard on the quarantine (Quarantine.requireAllows) reads recovery_quarantine alone and is not changed.
--
-- The only disposition is ORIGINAL_INTENT_RESOLVED. The database proves it again when the record is inserted: the
-- operation that the quarantine names as the only one that may complete its subject has succeeded with exactly the
-- recorded intent, in the scope that the lift states, and for a reservation it is the decision about that reservation
-- and the reservation is terminal. There is no void, no compensation and no other disposition.
--
-- The mode LIFT is admitted by the database only in the lease phase RECONCILING while the gate row is not OPEN, and
-- only quarantine_lift names it: no table that holds money does.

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
    IF mode IN ('REASSERT', 'RESOLVE')
            AND (gate.phase <> 'REASSERTING' OR split_part(want, ':', 3) <> 'REASSERTING') THEN
        RAISE EXCEPTION 'RECOVERY_IN_PROGRESS: the gate is % and the lease phase is %',
            gate.phase, split_part(want, ':', 3);
    END IF;
    IF mode = 'QUARANTINE' AND split_part(want, ':', 3) <> 'RECONCILING' THEN
        RAISE EXCEPTION 'RECOVERY_IN_PROGRESS: a quarantine needs the lease phase RECONCILING, it is %',
            split_part(want, ':', 3);
    END IF;
    IF mode = 'LIFT' AND (gate.phase = 'OPEN' OR split_part(want, ':', 3) <> 'RECONCILING') THEN
        RAISE EXCEPTION 'RECOVERY_IN_PROGRESS: a lift needs the lease phase RECONCILING and a gate that is not open;'
            ' the gate is % and the lease phase is %', gate.phase, split_part(want, ':', 3);
    END IF;
    RETURN NULL;
END $$;

DO $$
BEGIN
    EXECUTE format('ALTER FUNCTION recovery_assert_admitted() SET search_path = %I, pg_temp', current_schema());
END $$;

CREATE TABLE quarantine_lift (
    finding_id           text        PRIMARY KEY REFERENCES recovery_quarantine (finding_id),
    lift_incident_id     uuid        NOT NULL,
    lift_epoch           bigint      NOT NULL CHECK (lift_epoch >= 1),
    disposition          text        NOT NULL CHECK (disposition = 'ORIGINAL_INTENT_RESOLVED'),
    scope                text        NOT NULL CHECK (scope ~ '^[A-Za-z0-9._+-]{1,80}$'),
    lift_request_digest  char(64)    NOT NULL CHECK (lift_request_digest ~ '^[0-9a-f]{64}$'),
    authorization_digest char(64)    NOT NULL CHECK (authorization_digest ~ '^[0-9a-f]{64}$'),
    approvals_digest     char(64)    NOT NULL CHECK (approvals_digest ~ '^[0-9a-f]{64}$'),
    technical_digest     char(64)    NOT NULL CHECK (technical_digest ~ '^[0-9a-f]{64}$'),
    financial_digest     char(64)    NOT NULL CHECK (financial_digest ~ '^[0-9a-f]{64}$'),
    basis_run_digest     char(64)    NOT NULL CHECK (basis_run_digest ~ '^[0-9a-f]{64}$'),
    basis_run_sequence   bigint      NOT NULL CHECK (basis_run_sequence >= 1),
    trust_version        bigint      NOT NULL CHECK (trust_version >= 1),
    recorded_at          timestamptz NOT NULL DEFAULT now()
);

-- Runs with the rights of the caller, never of the owner of the function: it reads what the runtime role may read.
CREATE FUNCTION guard_quarantine_lift() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    quarantine recovery_quarantine;
    operation  money_operation;
    stake      reservation;
BEGIN
    SELECT * INTO quarantine FROM recovery_quarantine WHERE finding_id = NEW.finding_id;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'LIFT_REFUSED: finding % is not quarantined here', NEW.finding_id;
    END IF;
    IF quarantine.category = 'LEGACY' THEN
        RAISE EXCEPTION 'LIFT_REFUSED: the intent of a legacy record cannot be verified, so its quarantine is not lifted';
    END IF;
    IF NEW.lift_epoch < quarantine.epoch THEN
        RAISE EXCEPTION 'LIFT_REFUSED: a lift is never earlier than its quarantine';
    END IF;
    SELECT * INTO operation FROM money_operation WHERE id = quarantine.expected_operation_id;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'LIFT_REFUSED: the expected operation of finding % does not exist', NEW.finding_id;
    END IF;
    IF operation.status <> 'SUCCEEDED' OR operation.step <> 'DONE' THEN
        RAISE EXCEPTION 'LIFT_REFUSED: the expected operation is % and has not succeeded', operation.status;
    END IF;
    IF operation.payload_hash <> quarantine.intent_hash THEN
        RAISE EXCEPTION 'LIFT_REFUSED: the operation did not complete by the recorded intent';
    END IF;
    IF operation.tenant_id::text || '.' || operation.book_id::text <> NEW.scope THEN
        RAISE EXCEPTION 'LIFT_REFUSED: the operation is not in the scope of the lift';
    END IF;
    IF quarantine.category = 'OPERATION' THEN
        IF operation.id <> quarantine.subject THEN
            RAISE EXCEPTION 'LIFT_REFUSED: the quarantined operation is not the one that succeeded';
        END IF;
    ELSE
        IF operation.reservation_id IS DISTINCT FROM quarantine.subject
                OR operation.type NOT IN ('FINALIZE_WIN', 'FINALIZE_LOSS', 'FINALIZE_PAYOUT', 'CANCEL') THEN
            RAISE EXCEPTION 'LIFT_REFUSED: the operation is not the decision about the quarantined reservation';
        END IF;
        SELECT * INTO stake FROM reservation WHERE reservation_id = quarantine.subject;
        IF NOT FOUND
                OR stake.state NOT IN ('SETTLED_WIN', 'SETTLED_LOSS', 'SETTLED_PAYOUT', 'VOIDED')
                OR stake.tenant_id::text || '.' || stake.book_id::text <> NEW.scope THEN
            RAISE EXCEPTION 'LIFT_REFUSED: the quarantined reservation is not terminal in the scope of the lift';
        END IF;
    END IF;
    RETURN NEW;
END $$;

DO $$
BEGIN
    EXECUTE format('ALTER FUNCTION guard_quarantine_lift() SET search_path = %I, pg_temp', current_schema());
END $$;

CREATE TRIGGER quarantine_lift_proof BEFORE INSERT ON quarantine_lift
    FOR EACH ROW EXECUTE FUNCTION guard_quarantine_lift();
CREATE TRIGGER quarantine_lift_append_only BEFORE UPDATE OR DELETE ON quarantine_lift
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER quarantine_lift_no_truncate BEFORE TRUNCATE ON quarantine_lift
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_reject_mutation();
CREATE TRIGGER quarantine_lift_admitted AFTER INSERT OR UPDATE ON quarantine_lift
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('LIFT');

GRANT SELECT, INSERT ON quarantine_lift TO transactions_app;

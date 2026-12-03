-- ADR-020: the recovery gate of wallet. The gate is the local half of the recovery fence: the
-- control plane states the epoch and phase, the service moves this row to match it, and every
-- change of a financial table must be admitted under it. A restored database brings back an
-- old gate row; an old row cannot open anything, because admission also needs a verified lease
-- of the same epoch.

CREATE TABLE recovery_gate (
    singleton            boolean     PRIMARY KEY DEFAULT true CHECK (singleton),
    epoch                bigint      NOT NULL CHECK (epoch >= 0),
    phase                text        NOT NULL CHECK (phase IN ('OPEN', 'FENCED', 'REASSERTING')),
    authorization_digest char(64),
    control_head         text        NOT NULL,
    changed_at           timestamptz NOT NULL DEFAULT now(),
    CHECK (phase <> 'OPEN' OR epoch = 0 OR authorization_digest IS NOT NULL)
);

-- A deployment starts fenced. Only a verified lease of the control plane opens it.
INSERT INTO recovery_gate (epoch, phase, authorization_digest, control_head)
VALUES (0, 'FENCED', NULL, '0:' || repeat('0', 64));

CREATE TABLE recovery_gate_event (
    id                   bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    epoch                bigint      NOT NULL,
    phase                text        NOT NULL,
    authorization_digest char(64),
    control_head         text        NOT NULL,
    recorded_xact        xid8        NOT NULL,
    recorded_at          timestamptz NOT NULL DEFAULT now()
);

-- The counter that a restore sets back. Each lease request reports it.
CREATE SEQUENCE recovery_watermark;

CREATE FUNCTION recovery_reject_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'append-only: % of % is refused', TG_OP, TG_TABLE_NAME;
END $$;

CREATE FUNCTION recovery_stamp_event() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    -- Whatever the writer supplied.
    NEW.recorded_xact := pg_current_xact_id();
    RETURN NEW;
END $$;

-- The epoch never decreases, and an open gate carries the authorization that opened it. Within an
-- epoch the gate may be changed in either direction, because a service rewrites a gate that does not
-- agree with its lease.
CREATE FUNCTION recovery_guard_gate() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.singleton IS DISTINCT FROM OLD.singleton THEN
        RAISE EXCEPTION 'the recovery gate is one row';
    END IF;
    IF NEW.epoch < OLD.epoch THEN
        RAISE EXCEPTION 'the recovery epoch never decreases';
    END IF;
    IF NEW.phase = 'OPEN' AND NEW.epoch > 0 AND NEW.authorization_digest IS NULL THEN
        RAISE EXCEPTION 'an open gate carries the authorization that opened it';
    END IF;
    RETURN NEW;
END $$;

-- A change of the gate needs its event, written by the same transaction.
CREATE FUNCTION recovery_require_event() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM recovery_gate_event
                   WHERE recorded_xact = pg_current_xact_id() AND epoch = NEW.epoch AND phase = NEW.phase
                       AND authorization_digest IS NOT DISTINCT FROM NEW.authorization_digest
                       AND control_head = NEW.control_head) THEN
        RAISE EXCEPTION 'a change of the recovery gate needs its event in the same transaction';
    END IF;
    RETURN NULL;
END $$;

CREATE TRIGGER recovery_gate_guard BEFORE UPDATE ON recovery_gate
    FOR EACH ROW EXECUTE FUNCTION recovery_guard_gate();
CREATE CONSTRAINT TRIGGER recovery_gate_logged AFTER UPDATE ON recovery_gate
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION recovery_require_event();
CREATE TRIGGER recovery_gate_event_stamp BEFORE INSERT ON recovery_gate_event
    FOR EACH ROW EXECUTE FUNCTION recovery_stamp_event();
CREATE TRIGGER recovery_gate_event_append_only BEFORE UPDATE OR DELETE ON recovery_gate_event
    FOR EACH ROW EXECUTE FUNCTION recovery_reject_mutation();
CREATE TRIGGER recovery_gate_keep BEFORE DELETE ON recovery_gate
    FOR EACH ROW EXECUTE FUNCTION recovery_reject_mutation();
CREATE TRIGGER recovery_gate_no_truncate BEFORE TRUNCATE ON recovery_gate
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_reject_mutation();
CREATE TRIGGER recovery_gate_event_no_truncate BEFORE TRUNCATE ON recovery_gate_event
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_reject_mutation();

-- Every change of a financial table must be admitted. The transaction states its epoch and mode
-- ('<epoch>:<mode>') after it has read the gate; this reads the gate again, FOR SHARE, so that it
-- conflicts with a change of the gate. A statement that skipped admission fails here. The role of
-- the service can still set the value itself: this stops a mistake and a path that was forgotten,
-- not a compromised runtime role.
CREATE FUNCTION recovery_assert_admitted() RETURNS trigger LANGUAGE plpgsql AS $$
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
    IF mode = 'REASSERT' AND gate.phase <> 'REASSERTING' THEN
        RAISE EXCEPTION 'RECOVERY_IN_PROGRESS: the gate is %', gate.phase;
    END IF;
    RETURN NULL;
END $$;

CREATE TRIGGER wallet_account_admitted AFTER INSERT OR UPDATE ON wallet_account
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'REASSERT', 'FREEZE');
CREATE TRIGGER fund_hold_admitted AFTER INSERT OR UPDATE ON fund_hold
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'REASSERT');
CREATE TRIGGER wallet_movement_admitted AFTER INSERT OR UPDATE ON wallet_movement
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'REASSERT');
CREATE TRIGGER command_receipt_admitted AFTER INSERT OR UPDATE ON command_receipt
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'REASSERT');
CREATE TRIGGER operation_claim_admitted AFTER INSERT OR UPDATE ON operation_claim
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'REASSERT');
CREATE TRIGGER hold_decision_admitted AFTER INSERT OR UPDATE ON hold_decision
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'REASSERT');
CREATE TRIGGER unfreeze_request_admitted AFTER INSERT OR UPDATE ON unfreeze_request
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'REASSERT');
CREATE TRIGGER outbox_event_admitted AFTER INSERT OR UPDATE ON outbox_event
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'REASSERT', 'FREEZE');

GRANT SELECT, UPDATE (epoch, phase, authorization_digest, control_head, changed_at) ON recovery_gate TO wallet_app;
GRANT SELECT, INSERT ON recovery_gate_event TO wallet_app;
GRANT USAGE ON SEQUENCE recovery_watermark TO wallet_app;

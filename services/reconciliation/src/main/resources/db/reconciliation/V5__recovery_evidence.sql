-- ADR-019 M7: a run can be a recovery run, whose epoch, incident, checkpoint and evidence digest are
-- part of what it states, and the freezes that this service saw confirmed are remembered so that a
-- freeze lost in a Wallet restore can be found.

ALTER TABLE reconciliation_run
    ADD COLUMN mode                text   NOT NULL DEFAULT 'ROUTINE' CHECK (mode IN ('ROUTINE', 'RECOVERY')),
    ADD COLUMN recovery_epoch      bigint CHECK (recovery_epoch >= 0),
    ADD COLUMN incident_id         uuid,
    ADD COLUMN checkpoint_sequence bigint CHECK (checkpoint_sequence >= 0),
    ADD COLUMN uncertain           int    NOT NULL DEFAULT 0,
    ADD COLUMN findings            int    NOT NULL DEFAULT 0,
    ADD COLUMN evidence_digest     char(64) CHECK (evidence_digest ~ '^[0-9a-f]{64}$'),
    ADD CONSTRAINT recovery_run_states_its_binding CHECK (
        mode = 'ROUTINE'
        OR (recovery_epoch IS NOT NULL AND incident_id IS NOT NULL AND checkpoint_sequence IS NOT NULL)),
    ADD CONSTRAINT routine_run_has_no_binding CHECK (
        mode = 'RECOVERY'
        OR (recovery_epoch IS NULL AND incident_id IS NULL AND checkpoint_sequence IS NULL
            AND evidence_digest IS NULL)),
    -- A recovery run never passes with a finding, an uncertain wallet or without its evidence.
    ADD CONSTRAINT recovery_pass_needs_evidence CHECK (
        mode = 'ROUTINE' OR status <> 'PASSED'
        OR (findings = 0 AND uncertain = 0 AND discrepant = 0 AND orphans = 0 AND evidence_digest IS NOT NULL)),
    ADD CONSTRAINT passed_is_not_uncertain CHECK (status <> 'PASSED' OR uncertain = 0);

ALTER TABLE discrepancy DROP CONSTRAINT discrepancy_kind_check;
ALTER TABLE discrepancy ADD CONSTRAINT discrepancy_kind_check CHECK (kind IN (
    'MOVEMENT_WITHOUT_JOURNAL', 'JOURNAL_WITHOUT_MOVEMENT', 'AMOUNT_MISMATCH', 'OPERATION_MISMATCH',
    'BALANCE_MISMATCH', 'ORPHAN_LEDGER_ACCOUNT', 'BLOCKED_UNAPPLIED_JOURNAL',
    'RESERVATION_WITHOUT_HOLD', 'RESERVATION_STATE_MISMATCH', 'ORPHAN_HOLD',
    'UNKNOWN_OPERATION', 'INTENT_MISMATCH', 'LEGACY_UNVERIFIABLE', 'MISSING_EFFECT',
    'JOURNAL_ID_MISMATCH', 'EFFECT_OF_REJECTED', 'DUPLICATE_SETTLEMENT', 'SETTLEMENT_MISMATCH',
    'HOLD_DECISION_MISMATCH', 'FREEZE_REGRESSION'));

-- The highest freeze sequence that the Wallet confirmed. It is evidence, so it is never changed.
CREATE TABLE wallet_freeze_record (
    tenant_id       uuid        NOT NULL,
    book_id         uuid        NOT NULL,
    wallet_id       uuid        NOT NULL,
    freeze_sequence bigint      NOT NULL CHECK (freeze_sequence >= 1),
    run_id          uuid        NOT NULL REFERENCES reconciliation_run (id),
    recorded_at     timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (wallet_id, freeze_sequence)
);

CREATE FUNCTION reject_freeze_record_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'a freeze record is evidence and cannot be changed';
END $$;

CREATE TRIGGER wallet_freeze_record_keep BEFORE UPDATE OR DELETE ON wallet_freeze_record
    FOR EACH ROW EXECUTE FUNCTION reject_freeze_record_change();
CREATE TRIGGER wallet_freeze_record_admitted AFTER INSERT OR UPDATE ON wallet_freeze_record
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'RECONCILE', 'FREEZE');

GRANT SELECT, INSERT ON wallet_freeze_record TO reconciliation_app;

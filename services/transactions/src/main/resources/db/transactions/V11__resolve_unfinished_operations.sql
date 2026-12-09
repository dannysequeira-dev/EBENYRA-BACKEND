-- ADR-024 slice H1-B: the record of the resolution of unfinished operations, and the writes that the admission
-- mode RESOLVE admits.
--
-- During a recovery, an operation that was pending at the checkpoint is advanced, finished or rejected only by the
-- resolution of its own evidence, under RESOLVE, and only in the reassertion phase (V10 states the phase rule). It
-- never creates an operation, a reservation, an intent decision or a resume request, so no insert trigger names it.
--
-- REASSERT no longer changes an operation, a reservation, a step receipt or an outbox event: a reassertion sends
-- effects to the owners and keeps its own records, and nothing in it advanced those tables. RESOLVE is now the only
-- recovery mode that does. RECORD, REGULAR and INTAKE are unchanged.
DROP TRIGGER money_operation_update_admitted ON money_operation;
CREATE TRIGGER money_operation_update_admitted AFTER UPDATE ON money_operation
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'INTAKE', 'RECORD', 'RESOLVE');
DROP TRIGGER reservation_update_admitted ON reservation;
CREATE TRIGGER reservation_update_admitted AFTER UPDATE ON reservation
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'INTAKE', 'RECORD', 'RESOLVE');
DROP TRIGGER step_receipt_admitted ON step_receipt;
CREATE TRIGGER step_receipt_admitted AFTER INSERT OR UPDATE ON step_receipt
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'RECORD', 'RESOLVE');
DROP TRIGGER outbox_event_admitted ON outbox_event;
CREATE TRIGGER outbox_event_admitted AFTER INSERT OR UPDATE ON outbox_event
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'INTAKE', 'RECORD', 'RESOLVE');

-- One row per operation that a pass examined: where it was, where the confirmed evidence led, the class of the
-- conclusion and the digest of the owner answers that it rests on. Nothing is updated or deleted; a later pass
-- appends a new row.
CREATE TABLE restore_operation (
    id             bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    incident_id    uuid        NOT NULL,
    epoch          bigint      NOT NULL CHECK (epoch >= 1),
    pass           int         NOT NULL CHECK (pass >= 1),
    operation_id   uuid        NOT NULL REFERENCES money_operation (id),
    scope          text        NOT NULL CHECK (scope ~ '^[A-Za-z0-9._+-]{1,80}$'),
    type           text        NOT NULL CHECK (type IN (
        'DEPOSIT', 'RESERVE', 'FINALIZE_WIN', 'FINALIZE_LOSS', 'FINALIZE_PAYOUT', 'CANCEL', 'REVERSE')),
    step_before    text        NOT NULL CHECK (step_before IN (
        'WALLET_VERIFY', 'WALLET_HOLD', 'WALLET_BIND', 'LEDGER_POST', 'LEDGER_REVERSE', 'WALLET_CAPTURE',
        'WALLET_CREDIT', 'WALLET_RELEASE', 'DONE')),
    step_after     text        NOT NULL CHECK (step_after IN (
        'WALLET_VERIFY', 'WALLET_HOLD', 'WALLET_BIND', 'LEDGER_POST', 'LEDGER_REVERSE', 'WALLET_CAPTURE',
        'WALLET_CREDIT', 'WALLET_RELEASE', 'DONE')),
    class          text        NOT NULL CHECK (class IN (
        'CONFIRMED', 'DEFINITIVE_REFUSAL', 'REFUSAL_AFTER_EFFECT', 'IDENTITY_CONFLICT', 'UNCERTAIN', 'UNDISPATCHED',
        'MISSING_RECEIPT_UNCERTAIN', 'COMPETING_DECISION', 'LEGACY', 'QUARANTINED', 'RECOVERY_BLOCKED')),
    action         text        NOT NULL CHECK (action IN (
        'ADVANCED', 'FINISHED', 'REJECTED', 'ESCALATED', 'RETRY', 'LEFT_AS_IS')),
    receipts_digest char(64)   NOT NULL CHECK (receipts_digest ~ '^[0-9a-f]{64}$'),
    recorded_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (incident_id, pass, operation_id)
);

CREATE TRIGGER restore_operation_append_only BEFORE UPDATE OR DELETE ON restore_operation
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER restore_operation_no_truncate BEFORE TRUNCATE ON restore_operation
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_reject_mutation();
CREATE TRIGGER restore_operation_admitted AFTER INSERT OR UPDATE ON restore_operation
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('RESOLVE');

GRANT SELECT, INSERT ON restore_operation TO transactions_app;

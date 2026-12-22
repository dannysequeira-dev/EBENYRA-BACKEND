-- One verdict per idempotency key for a new money intent. The first writer wins, so a retry that
-- evaluates the protection checks differently can never contradict the original: either the
-- operation exists, or the denial does, never both (ADR-002).
CREATE TABLE intent_decision (
    tenant_id       uuid        NOT NULL,
    book_id         uuid        NOT NULL,
    caller          text        NOT NULL,
    type            text        NOT NULL CHECK (type IN ('DEPOSIT', 'RESERVE')),
    idempotency_key text        NOT NULL,
    payload_hash    char(64)    NOT NULL,
    outcome         text        NOT NULL CHECK (outcome IN ('ACCEPTED', 'DENIED')),
    http_status     int,
    code            text,
    message         text,
    decided_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id, caller, type, idempotency_key),
    CHECK ((outcome = 'DENIED') = (http_status IS NOT NULL AND code IS NOT NULL AND message IS NOT NULL))
);

INSERT INTO intent_decision (tenant_id, book_id, caller, type, idempotency_key, payload_hash, outcome)
SELECT tenant_id, book_id, caller, type, idempotency_key, payload_hash, 'ACCEPTED'
FROM money_operation WHERE type IN ('DEPOSIT', 'RESERVE');

CREATE TRIGGER intent_decision_append_only BEFORE UPDATE OR DELETE ON intent_decision
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();

CREATE FUNCTION assert_intent_accepted() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM intent_decision
                   WHERE tenant_id = NEW.tenant_id AND book_id = NEW.book_id AND caller = NEW.caller
                       AND type = NEW.type AND idempotency_key = NEW.idempotency_key
                       AND payload_hash = NEW.payload_hash AND outcome = 'ACCEPTED') THEN
        RAISE EXCEPTION 'operation % has no accepted intent decision', NEW.id;
    END IF;
    RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER money_operation_intent AFTER INSERT ON money_operation
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
    WHEN (NEW.type IN ('DEPOSIT', 'RESERVE')) EXECUTE FUNCTION assert_intent_accepted();

-- Expiry is a term of the reservation, fixed when it is created. Absent means it never expires.
ALTER TABLE reservation ADD COLUMN expires_at timestamptz;
CREATE INDEX reservation_expiry ON reservation (product, expires_at)
    WHERE state = 'RESERVED' AND expires_at IS NOT NULL;

CREATE FUNCTION guard_reservation_expiry() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.expires_at IS DISTINCT FROM OLD.expires_at THEN
        RAISE EXCEPTION 'reservation % expiry is immutable', OLD.reservation_id;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER reservation_expiry_guard BEFORE UPDATE ON reservation
    FOR EACH ROW EXECUTE FUNCTION guard_reservation_expiry();

-- Maker-checker resolution of a blocked operation. The only resolution is to resume: the same
-- idempotent command is sent again. Nothing can force an outcome or edit a balance.
CREATE TABLE recovery_resume (
    id            uuid        PRIMARY KEY,
    operation_id  uuid        NOT NULL REFERENCES money_operation (id),
    -- Binds the request to one blockage; a later blockage needs a new request.
    lease_epoch   bigint      NOT NULL,
    requested_by  text        NOT NULL,
    reason        text        NOT NULL CHECK (length(reason) BETWEEN 1 AND 500),
    requested_at  timestamptz NOT NULL DEFAULT now(),
    approved_by   text,
    approved_at   timestamptz,
    approved_xact xid8,
    UNIQUE (operation_id, lease_epoch),
    CHECK (approved_by IS DISTINCT FROM requested_by),
    CHECK ((approved_by IS NULL) = (approved_at IS NULL))
);

CREATE FUNCTION guard_recovery_resume() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'recovery evidence cannot be deleted';
    ELSIF TG_OP = 'INSERT' THEN
        IF NEW.approved_by IS NOT NULL THEN
            RAISE EXCEPTION 'a resume request opens unapproved';
        END IF;
        NEW.approved_xact := NULL;
    ELSE
        IF OLD.approved_by IS NOT NULL OR NEW.approved_by IS NULL
            OR (NEW.id, NEW.operation_id, NEW.lease_epoch, NEW.requested_by, NEW.reason, NEW.requested_at)
                IS DISTINCT FROM
               (OLD.id, OLD.operation_id, OLD.lease_epoch, OLD.requested_by, OLD.reason, OLD.requested_at)
        THEN
            RAISE EXCEPTION 'a resume request can only be approved once';
        END IF;
        NEW.approved_xact := pg_current_xact_id();
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER recovery_resume_guard BEFORE INSERT OR UPDATE OR DELETE ON recovery_resume
    FOR EACH ROW EXECUTE FUNCTION guard_recovery_resume();

CREATE FUNCTION assert_unblock_approved() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM recovery_resume
                   WHERE operation_id = OLD.id AND lease_epoch = OLD.lease_epoch
                       AND approved_xact = pg_current_xact_id()) THEN
        RAISE EXCEPTION 'operation % is blocked and has no approved resume', OLD.id;
    END IF;
    IF NEW.lease_epoch <> OLD.lease_epoch + 1 THEN
        RAISE EXCEPTION 'operation % resume must fence earlier workers', OLD.id;
    END IF;
    RETURN NEW;
END $$;

-- The V1 guard with one change: instead of refusing every unblock, it freezes progress while
-- blocked, and money_operation_unblock requires the approval.
CREATE OR REPLACE FUNCTION guard_operation_update() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status <> 'PENDING' THEN
        RAISE EXCEPTION 'operation % is final', OLD.id;
    END IF;
    IF (NEW.id, NEW.tenant_id, NEW.book_id, NEW.caller, NEW.type, NEW.idempotency_key,
        NEW.payload_hash, NEW.wallet_id, NEW.reservation_id, NEW.original_operation_id,
        NEW.currency, NEW.amount_minor, NEW.capture_minor, NEW.credit_minor)
        IS DISTINCT FROM
       (OLD.id, OLD.tenant_id, OLD.book_id, OLD.caller, OLD.type, OLD.idempotency_key,
        OLD.payload_hash, OLD.wallet_id, OLD.reservation_id, OLD.original_operation_id,
        OLD.currency, OLD.amount_minor, OLD.capture_minor, OLD.credit_minor)
    THEN
        RAISE EXCEPTION 'operation % terms are immutable', OLD.id;
    END IF;
    IF (NEW.product, NEW.original_journal_id)
        IS DISTINCT FROM (OLD.product, OLD.original_journal_id)
        OR (OLD.journal_id IS NOT NULL AND NEW.journal_id IS DISTINCT FROM OLD.journal_id)
    THEN
        RAISE EXCEPTION 'operation % terms are immutable', OLD.id;
    END IF;
    IF OLD.recovery_blocked
        AND (NEW.step <> OLD.step OR NEW.status <> OLD.status
            OR NEW.journal_id IS DISTINCT FROM OLD.journal_id) THEN
        RAISE EXCEPTION 'operation % is blocked', OLD.id;
    END IF;
    IF NEW.step <> OLD.step AND NOT (
        (OLD.type = 'DEPOSIT' AND (OLD.step, NEW.step) IN (
            ('WALLET_VERIFY', 'LEDGER_POST'), ('LEDGER_POST', 'WALLET_CREDIT'),
            ('WALLET_CREDIT', 'DONE')))
        OR (OLD.type = 'RESERVE' AND (OLD.step, NEW.step) = ('WALLET_HOLD', 'DONE'))
        OR (OLD.type LIKE 'FINALIZE%' AND (OLD.step, NEW.step) IN (
            ('LEDGER_POST', 'WALLET_CAPTURE'), ('WALLET_CAPTURE', 'DONE')))
        OR (OLD.type = 'CANCEL' AND (OLD.step, NEW.step) = ('WALLET_RELEASE', 'DONE'))
        OR (OLD.type = 'REVERSE' AND (OLD.step, NEW.step) IN (
            ('WALLET_HOLD', 'LEDGER_REVERSE'), ('LEDGER_REVERSE', 'WALLET_CAPTURE'),
            ('LEDGER_REVERSE', 'WALLET_CREDIT'), ('LEDGER_REVERSE', 'DONE'),
            ('WALLET_CAPTURE', 'DONE'), ('WALLET_CREDIT', 'DONE')))
    ) THEN
        RAISE EXCEPTION 'operation % cannot move from % to %', OLD.id, OLD.step, NEW.step;
    END IF;
    -- Only a refused first check or hold proves that nothing durable happened.
    IF NEW.status = 'REJECTED' AND NOT (
        NEW.step = OLD.step
        AND (OLD.step = 'WALLET_VERIFY'
            OR (OLD.step = 'WALLET_HOLD' AND OLD.type IN ('RESERVE', 'REVERSE')))
    ) THEN
        RAISE EXCEPTION 'operation % cannot be rejected after an effect', OLD.id;
    END IF;
    IF NEW.lease_epoch < OLD.lease_epoch THEN
        RAISE EXCEPTION 'operation % lease epoch cannot decrease', OLD.id;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER money_operation_unblock BEFORE UPDATE ON money_operation
    FOR EACH ROW WHEN (OLD.recovery_blocked AND NOT NEW.recovery_blocked)
    EXECUTE FUNCTION assert_unblock_approved();

GRANT SELECT, INSERT ON intent_decision TO transactions_app;
GRANT SELECT, INSERT, UPDATE ON recovery_resume TO transactions_app;

-- ADR-019: a decision that the Wallet refuses its hold ends as rejected, having done nothing, and
-- leaves the reservation to be decided again. Without this, a decision that Transactions forgot in a
-- restore and a later one block each other for ever.
CREATE OR REPLACE FUNCTION guard_operation_insert() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.status <> 'PENDING' OR NEW.journal_id IS NOT NULL OR NEW.recovery_blocked
        OR NEW.attempts <> 0 OR NEW.lease_epoch <> 1
        -- Parenthesized so that PL/pgSQL does not read the first THEN as the end of the IF.
        OR NEW.step <> (CASE
            WHEN NEW.type = 'DEPOSIT' THEN 'WALLET_VERIFY'
            WHEN NEW.type = 'RESERVE' THEN 'WALLET_HOLD'
            WHEN NEW.type LIKE 'FINALIZE%' THEN 'WALLET_BIND'
            WHEN NEW.type = 'CANCEL' THEN 'WALLET_BIND'
            WHEN NEW.credit_minor > NEW.capture_minor THEN 'WALLET_HOLD'
            ELSE 'LEDGER_REVERSE'
        END)
    THEN
        RAISE EXCEPTION 'operation % must start at the beginning of its saga', NEW.id;
    END IF;
    RETURN NEW;
END $$;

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
            ('WALLET_BIND', 'LEDGER_POST'), ('LEDGER_POST', 'WALLET_CAPTURE'),
            ('WALLET_CAPTURE', 'DONE')))
        OR (OLD.type = 'CANCEL' AND (OLD.step, NEW.step) IN (
            ('WALLET_BIND', 'WALLET_RELEASE'), ('WALLET_RELEASE', 'DONE')))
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
        AND (OLD.step IN ('WALLET_VERIFY', 'WALLET_BIND')
            OR (OLD.step = 'WALLET_HOLD' AND OLD.type IN ('RESERVE', 'REVERSE')))
    ) THEN
        RAISE EXCEPTION 'operation % cannot be rejected after an effect', OLD.id;
    END IF;
    IF NEW.lease_epoch < OLD.lease_epoch THEN
        RAISE EXCEPTION 'operation % lease epoch cannot decrease', OLD.id;
    END IF;
    RETURN NEW;
END $$;

CREATE OR REPLACE FUNCTION guard_reservation_update() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (NEW.reservation_id, NEW.tenant_id, NEW.book_id, NEW.caller, NEW.wallet_id, NEW.product,
        NEW.currency, NEW.amount_minor)
        IS DISTINCT FROM
       (OLD.reservation_id, OLD.tenant_id, OLD.book_id, OLD.caller, OLD.wallet_id, OLD.product,
        OLD.currency, OLD.amount_minor)
    THEN
        RAISE EXCEPTION 'reservation % terms are immutable', OLD.reservation_id;
    END IF;
    IF (OLD.state, NEW.state) NOT IN (
        ('RESERVE_PENDING', 'RESERVED'), ('RESERVE_PENDING', 'RESERVE_REJECTED'),
        ('RESERVED', 'FINALIZE_PENDING'), ('RESERVED', 'RELEASE_PENDING'),
        ('FINALIZE_PENDING', 'RESERVED'), ('RELEASE_PENDING', 'RESERVED'),
        ('FINALIZE_PENDING', 'SETTLED_WIN'), ('FINALIZE_PENDING', 'SETTLED_LOSS'),
        ('FINALIZE_PENDING', 'SETTLED_PAYOUT'), ('RELEASE_PENDING', 'VOIDED'),
        ('SETTLED_WIN', 'REVERSAL_PENDING'), ('SETTLED_LOSS', 'REVERSAL_PENDING'),
        ('REVERSAL_PENDING', 'REVERSED'), ('REVERSAL_PENDING', 'SETTLED_WIN'),
        ('REVERSAL_PENDING', 'SETTLED_LOSS')
    ) THEN
        RAISE EXCEPTION 'reservation % cannot move from % to %',
            OLD.reservation_id, OLD.state, NEW.state;
    END IF;
    RETURN NEW;
END $$;

-- A refused decision must not occupy the reservation: only a live or successful one does.
DROP INDEX money_operation_one_decision;
CREATE UNIQUE INDEX money_operation_one_decision ON money_operation (reservation_id)
    WHERE type IN ('FINALIZE_WIN', 'FINALIZE_LOSS', 'FINALIZE_PAYOUT', 'CANCEL') AND status <> 'REJECTED';

-- A rejection that returns a reservation to RESERVED is allowed only with that rejection.
CREATE FUNCTION assert_returned_by_rejection() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM money_operation WHERE reservation_id = NEW.reservation_id
                   AND status = 'REJECTED' AND updated_at = now()) THEN
        RAISE EXCEPTION 'reservation % returns to reserved only with a rejected decision', NEW.reservation_id;
    END IF;
    RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER reservation_returned AFTER UPDATE ON reservation
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW WHEN (OLD.state IN ('FINALIZE_PENDING', 'RELEASE_PENDING') AND NEW.state = 'RESERVED')
    EXECUTE FUNCTION assert_returned_by_rejection();

-- S25 Transactions: monetary intents and the persisted money saga (ADR-002).

CREATE TABLE reservation (
    reservation_id uuid        PRIMARY KEY,
    tenant_id      uuid        NOT NULL,
    book_id        uuid        NOT NULL,
    caller         text        NOT NULL,
    wallet_id      uuid        NOT NULL,
    product        text        NOT NULL CHECK (product IN ('CASINO', 'CASHIER_WITHDRAWAL')),
    currency       char(3)     NOT NULL,
    amount_minor   bigint      NOT NULL CHECK (amount_minor > 0),
    state          text        NOT NULL CHECK (state IN (
        'RESERVE_PENDING', 'RESERVED', 'RESERVE_REJECTED', 'FINALIZE_PENDING', 'SETTLED_WIN',
        'SETTLED_LOSS', 'SETTLED_PAYOUT', 'RELEASE_PENDING', 'VOIDED', 'REVERSAL_PENDING',
        'REVERSED')),
    version        bigint      NOT NULL DEFAULT 0,
    created_at     timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE money_operation (
    id                    uuid        PRIMARY KEY,
    tenant_id             uuid        NOT NULL,
    book_id               uuid        NOT NULL,
    caller                text        NOT NULL,
    type                  text        NOT NULL CHECK (type IN (
        'DEPOSIT', 'RESERVE', 'FINALIZE_WIN', 'FINALIZE_LOSS', 'FINALIZE_PAYOUT', 'CANCEL',
        'REVERSE')),
    idempotency_key       text        NOT NULL,
    payload_hash          char(64)    NOT NULL,
    wallet_id             uuid        NOT NULL,
    reservation_id        uuid        REFERENCES reservation (reservation_id),
    original_operation_id uuid        REFERENCES money_operation (id),
    original_journal_id   uuid,
    product               text,
    currency              char(3)     NOT NULL,
    amount_minor          bigint      NOT NULL CHECK (amount_minor > 0),
    capture_minor         bigint      NOT NULL DEFAULT 0 CHECK (capture_minor >= 0),
    credit_minor          bigint      NOT NULL DEFAULT 0 CHECK (credit_minor >= 0),
    audit_reason          text,
    journal_id            uuid,
    step                  text        NOT NULL CHECK (step IN (
        'WALLET_VERIFY', 'WALLET_HOLD', 'LEDGER_POST', 'LEDGER_REVERSE', 'WALLET_CAPTURE',
        'WALLET_CREDIT', 'WALLET_RELEASE', 'DONE')),
    status                text        NOT NULL CHECK (status IN ('PENDING', 'SUCCEEDED', 'REJECTED')),
    status_reason         text,
    recovery_blocked      boolean     NOT NULL DEFAULT false,
    attempts              int         NOT NULL DEFAULT 0,
    next_attempt_at       timestamptz NOT NULL DEFAULT now(),
    lease_epoch           bigint      NOT NULL DEFAULT 1,
    lease_expires_at      timestamptz NOT NULL,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, book_id, caller, type, idempotency_key),
    CHECK ((status = 'SUCCEEDED') = (step = 'DONE'))
);

-- The commit decision: at most one terminal operation can ever exist for a reservation.
CREATE UNIQUE INDEX money_operation_one_decision ON money_operation (reservation_id)
    WHERE type IN ('FINALIZE_WIN', 'FINALIZE_LOSS', 'FINALIZE_PAYOUT', 'CANCEL');
-- At most one reversal that is live or has succeeded.
CREATE UNIQUE INDEX money_operation_one_reversal ON money_operation (original_operation_id)
    WHERE type = 'REVERSE' AND status <> 'REJECTED';
CREATE INDEX money_operation_recovery ON money_operation (next_attempt_at)
    WHERE status = 'PENDING' AND NOT recovery_blocked;

CREATE TABLE step_receipt (
    operation_id uuid        NOT NULL REFERENCES money_operation (id),
    step         text        NOT NULL,
    reference    text,
    lease_epoch  bigint      NOT NULL,
    recorded_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (operation_id, step)
);

CREATE TABLE outbox_event (
    event_id          uuid        PRIMARY KEY,
    sequence          bigint      GENERATED ALWAYS AS IDENTITY,
    event_type        text        NOT NULL,
    schema_version    int         NOT NULL,
    aggregate_type    text        NOT NULL,
    aggregate_id      uuid        NOT NULL,
    aggregate_version bigint      NOT NULL,
    tenant_id         uuid        NOT NULL,
    book_id           uuid        NOT NULL,
    correlation_id    text,
    producer          text        NOT NULL,
    payload           jsonb       NOT NULL,
    recorded_at       timestamptz NOT NULL DEFAULT now(),
    published_at      timestamptz
);

CREATE FUNCTION reject_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END $$;

CREATE TRIGGER step_receipt_append_only BEFORE UPDATE OR DELETE ON step_receipt
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();

-- A finished operation is final, and the terms of any operation never change.
CREATE FUNCTION guard_operation_update() RETURNS trigger LANGUAGE plpgsql AS $$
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
    IF OLD.recovery_blocked AND NOT NEW.recovery_blocked THEN
        -- Unblocking needs a governed resolution workflow that does not exist yet.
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

CREATE TRIGGER money_operation_guard BEFORE UPDATE ON money_operation
    FOR EACH ROW EXECUTE FUNCTION guard_operation_update();

CREATE FUNCTION guard_reservation_update() RETURNS trigger LANGUAGE plpgsql AS $$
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

CREATE TRIGGER reservation_guard BEFORE UPDATE ON reservation
    FOR EACH ROW EXECUTE FUNCTION guard_reservation_update();

-- The graphs start where they must: nothing can be created part way through.
CREATE FUNCTION guard_operation_insert() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.status <> 'PENDING' OR NEW.journal_id IS NOT NULL OR NEW.recovery_blocked
        OR NEW.attempts <> 0 OR NEW.lease_epoch <> 1
        -- Parenthesized so that PL/pgSQL does not read the first THEN as the end of the IF.
        OR NEW.step <> (CASE
            WHEN NEW.type = 'DEPOSIT' THEN 'WALLET_VERIFY'
            WHEN NEW.type = 'RESERVE' THEN 'WALLET_HOLD'
            WHEN NEW.type LIKE 'FINALIZE%' THEN 'LEDGER_POST'
            WHEN NEW.type = 'CANCEL' THEN 'WALLET_RELEASE'
            WHEN NEW.credit_minor > NEW.capture_minor THEN 'WALLET_HOLD'
            ELSE 'LEDGER_REVERSE'
        END)
    THEN
        RAISE EXCEPTION 'operation % must start at the beginning of its saga', NEW.id;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER money_operation_start BEFORE INSERT ON money_operation
    FOR EACH ROW EXECUTE FUNCTION guard_operation_insert();

CREATE FUNCTION guard_reservation_insert() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.state <> 'RESERVE_PENDING' OR NEW.version <> 0 THEN
        RAISE EXCEPTION 'reservation % must start pending', NEW.reservation_id;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER reservation_start BEFORE INSERT ON reservation
    FOR EACH ROW EXECUTE FUNCTION guard_reservation_insert();

GRANT SELECT, INSERT, UPDATE ON reservation, money_operation TO transactions_app;
GRANT SELECT, INSERT ON step_receipt, outbox_event TO transactions_app;

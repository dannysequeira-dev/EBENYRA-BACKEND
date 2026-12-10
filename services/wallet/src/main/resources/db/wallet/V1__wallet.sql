-- S24 Wallet: spendability, holds and the append-only balance control journal.

CREATE TABLE wallet_account (
    id              uuid        PRIMARY KEY,
    tenant_id       uuid        NOT NULL,
    book_id         uuid        NOT NULL,
    player_ref      uuid        NOT NULL,
    currency        char(3)     NOT NULL,
    available_minor bigint      NOT NULL DEFAULT 0 CHECK (available_minor >= 0),
    held_minor      bigint      NOT NULL DEFAULT 0 CHECK (held_minor >= 0),
    version         bigint      NOT NULL DEFAULT 0,
    updated_xact    xid8,
    created_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, book_id, player_ref, currency)
);

CREATE TABLE fund_hold (
    hold_id               uuid        PRIMARY KEY,
    tenant_id             uuid        NOT NULL,
    book_id               uuid        NOT NULL,
    wallet_id             uuid        NOT NULL REFERENCES wallet_account (id),
    amount_minor          bigint      NOT NULL CHECK (amount_minor > 0),
    state                 text        NOT NULL CHECK (state IN ('ACTIVE', 'CAPTURED', 'RELEASED')),
    captured_minor        bigint      NOT NULL DEFAULT 0 CHECK (captured_minor >= 0),
    released_minor        bigint      NOT NULL DEFAULT 0 CHECK (released_minor >= 0),
    opened_operation_id   uuid        NOT NULL,
    terminal_operation_id uuid,
    created_at            timestamptz NOT NULL DEFAULT now(),
    CHECK (
        (state = 'ACTIVE' AND captured_minor = 0 AND released_minor = 0
            AND terminal_operation_id IS NULL)
        OR (state = 'CAPTURED' AND captured_minor > 0
            AND captured_minor + released_minor = amount_minor AND terminal_operation_id IS NOT NULL)
        OR (state = 'RELEASED' AND captured_minor = 0
            AND released_minor = amount_minor AND terminal_operation_id IS NOT NULL)
    )
);
CREATE INDEX fund_hold_wallet ON fund_hold (wallet_id) WHERE state = 'ACTIVE';

CREATE TABLE wallet_movement (
    id              uuid        PRIMARY KEY,
    tenant_id       uuid        NOT NULL,
    book_id         uuid        NOT NULL,
    wallet_id       uuid        NOT NULL REFERENCES wallet_account (id),
    kind            text        NOT NULL CHECK (kind IN ('HOLD', 'RELEASE', 'CAPTURE', 'CREDIT')),
    amount_minor    bigint      NOT NULL CHECK (amount_minor > 0),
    hold_id         uuid        REFERENCES fund_hold (hold_id),
    operation_id    uuid        NOT NULL,
    journal_id      uuid,
    available_after bigint      NOT NULL,
    held_after      bigint      NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    created_xact    xid8        NOT NULL DEFAULT pg_current_xact_id(),
    -- Permanent value changes reference exactly one confirmed journal; holds never do.
    CHECK ((kind IN ('CAPTURE', 'CREDIT')) = (journal_id IS NOT NULL))
);
-- One journal can capture at most once and credit at most once.
CREATE UNIQUE INDEX wallet_movement_journal ON wallet_movement (journal_id, kind)
    WHERE journal_id IS NOT NULL;
-- Defence in depth: one money operation applies each kind of movement at most once, whatever
-- command key it presents.
CREATE UNIQUE INDEX wallet_movement_operation ON wallet_movement (tenant_id, book_id, operation_id, kind);
CREATE INDEX wallet_movement_wallet ON wallet_movement (wallet_id, created_at);
CREATE INDEX wallet_movement_xact ON wallet_movement (wallet_id, created_xact);

CREATE TABLE command_receipt (
    tenant_id    uuid        NOT NULL,
    book_id      uuid        NOT NULL,
    command_key  text        NOT NULL,
    payload_hash char(64)    NOT NULL,
    response     text,
    created_at   timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id, command_key)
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

CREATE TRIGGER wallet_movement_append_only
    BEFORE UPDATE OR DELETE ON wallet_movement
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();

-- A hold reaches a terminal state at most once and its identity never changes.
CREATE FUNCTION guard_hold_transition() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.state <> 'ACTIVE' THEN
        RAISE EXCEPTION 'hold % is already terminal', OLD.hold_id;
    END IF;
    IF (NEW.hold_id, NEW.wallet_id, NEW.tenant_id, NEW.book_id, NEW.amount_minor)
        IS DISTINCT FROM (OLD.hold_id, OLD.wallet_id, OLD.tenant_id, OLD.book_id, OLD.amount_minor)
    THEN
        RAISE EXCEPTION 'hold % identity is immutable', OLD.hold_id;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER fund_hold_transition
    BEFORE UPDATE ON fund_hold
    FOR EACH ROW EXECUTE FUNCTION guard_hold_transition();

CREATE FUNCTION stamp_movement() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.created_xact := pg_current_xact_id();
    RETURN NEW;
END $$;

CREATE TRIGGER wallet_movement_stamp BEFORE INSERT ON wallet_movement
    FOR EACH ROW EXECUTE FUNCTION stamp_movement();

CREATE FUNCTION guard_account_write() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.available_minor <> 0 OR NEW.held_minor <> 0 THEN
            RAISE EXCEPTION 'a wallet opens empty';
        END IF;
        NEW.updated_xact := NULL;
    ELSIF (NEW.id, NEW.tenant_id, NEW.book_id, NEW.player_ref, NEW.currency)
        IS DISTINCT FROM (OLD.id, OLD.tenant_id, OLD.book_id, OLD.player_ref, OLD.currency)
    THEN
        RAISE EXCEPTION 'wallet % identity is immutable', OLD.id;
    ELSIF OLD.updated_xact = pg_current_xact_id() THEN
        -- One command changes a wallet once; otherwise one movement could explain two changes.
        -- The top-level transaction id also covers savepoints.
        RAISE EXCEPTION 'wallet % already changed in this transaction', OLD.id;
    ELSE
        NEW.updated_xact := pg_current_xact_id();
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER wallet_account_write BEFORE INSERT OR UPDATE ON wallet_account
    FOR EACH ROW EXECUTE FUNCTION guard_account_write();

-- No hidden balance edit: at commit, every change must equal the effect of the movements written by
-- the same transaction. Whether a referenced journal exists is checked by reconciliation (S29).
CREATE FUNCTION assert_balance_explained() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    available_delta numeric;
    held_delta      numeric;
BEGIN
    SELECT coalesce(sum(CASE kind WHEN 'HOLD' THEN -amount_minor
                                  WHEN 'RELEASE' THEN amount_minor
                                  WHEN 'CREDIT' THEN amount_minor ELSE 0 END), 0),
           coalesce(sum(CASE kind WHEN 'HOLD' THEN amount_minor
                                  WHEN 'RELEASE' THEN -amount_minor
                                  WHEN 'CAPTURE' THEN -amount_minor ELSE 0 END), 0)
        INTO available_delta, held_delta
        FROM wallet_movement
        WHERE wallet_id = NEW.id AND created_xact = pg_current_xact_id();
    IF NEW.available_minor - OLD.available_minor <> available_delta
        OR NEW.held_minor - OLD.held_minor <> held_delta THEN
        RAISE EXCEPTION 'wallet % balance change is not explained by its movements', NEW.id;
    END IF;
    IF NEW.held_minor <> (SELECT coalesce(sum(amount_minor), 0) FROM fund_hold
                          WHERE wallet_id = NEW.id AND state = 'ACTIVE') THEN
        RAISE EXCEPTION 'wallet % held balance differs from its active holds', NEW.id;
    END IF;
    RETURN NULL;
END $$;

-- Neither a movement nor a hold may exist without the wallet changing in the same transaction.
CREATE FUNCTION assert_wallet_changed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM wallet_account
                   WHERE id = NEW.wallet_id AND updated_xact = pg_current_xact_id()) THEN
        RAISE EXCEPTION '% row has no matching wallet change', TG_TABLE_NAME;
    END IF;
    RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER wallet_movement_applied AFTER INSERT ON wallet_movement
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION assert_wallet_changed();
CREATE CONSTRAINT TRIGGER fund_hold_applied AFTER INSERT OR UPDATE ON fund_hold
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION assert_wallet_changed();

CREATE FUNCTION guard_hold_insert() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.state <> 'ACTIVE' THEN
        RAISE EXCEPTION 'a hold opens active';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER fund_hold_insert BEFORE INSERT ON fund_hold
    FOR EACH ROW EXECUTE FUNCTION guard_hold_insert();

CREATE CONSTRAINT TRIGGER wallet_balance_explained AFTER UPDATE ON wallet_account
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION assert_balance_explained();

-- A recorded receipt is what a replay returns, so it can be written once.
CREATE FUNCTION guard_receipt_update() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.response IS NOT NULL
        OR (NEW.tenant_id, NEW.book_id, NEW.command_key, NEW.payload_hash)
            IS DISTINCT FROM (OLD.tenant_id, OLD.book_id, OLD.command_key, OLD.payload_hash)
    THEN
        RAISE EXCEPTION 'command receipt is immutable';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER command_receipt_once BEFORE UPDATE ON command_receipt
    FOR EACH ROW EXECUTE FUNCTION guard_receipt_update();

GRANT SELECT, INSERT, UPDATE ON wallet_account, fund_hold, command_receipt TO wallet_app;
GRANT SELECT, INSERT ON wallet_movement, outbox_event TO wallet_app;

-- S29 Reconciliation: runs and discrepancy evidence. It owns no balance and corrects nothing.

CREATE TABLE reconciliation_run (
    id           uuid        PRIMARY KEY,
    tenant_id    uuid        NOT NULL,
    book_id      uuid        NOT NULL,
    requested_by text        NOT NULL,
    status       text        NOT NULL CHECK (status IN (
        'RUNNING', 'PASSED', 'DISCREPANCIES', 'INCONCLUSIVE', 'FAILED')),
    consistent   int         NOT NULL DEFAULT 0,
    in_flight    int         NOT NULL DEFAULT 0,
    inconclusive int         NOT NULL DEFAULT 0,
    discrepant   int         NOT NULL DEFAULT 0,
    started_at   timestamptz NOT NULL DEFAULT now(),
    finished_at  timestamptz,
    -- A pass cannot hide drift or an unanswered wallet.
    CHECK (status <> 'PASSED' OR (discrepant = 0 AND inconclusive = 0 AND in_flight = 0))
);

CREATE TABLE discrepancy (
    id            uuid        PRIMARY KEY,
    run_id        uuid        NOT NULL REFERENCES reconciliation_run (id),
    tenant_id     uuid        NOT NULL,
    book_id       uuid        NOT NULL,
    wallet_id     uuid        NOT NULL,
    kind          text        NOT NULL CHECK (kind IN (
        'MOVEMENT_WITHOUT_JOURNAL', 'JOURNAL_WITHOUT_MOVEMENT', 'AMOUNT_MISMATCH',
        'OPERATION_MISMATCH', 'BALANCE_MISMATCH')),
    journal_id    uuid,
    detail        text        NOT NULL,
    wallet_frozen boolean     NOT NULL DEFAULT false,
    detected_at   timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX discrepancy_scope ON discrepancy (tenant_id, book_id, detected_at);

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

CREATE FUNCTION guard_run_update() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status <> 'RUNNING' THEN
        RAISE EXCEPTION 'run % is final', OLD.id;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER reconciliation_run_final BEFORE UPDATE ON reconciliation_run
    FOR EACH ROW EXECUTE FUNCTION guard_run_update();

CREATE FUNCTION reject_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% evidence cannot be deleted', TG_TABLE_NAME;
END $$;

CREATE TRIGGER discrepancy_keep BEFORE DELETE ON discrepancy
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();

GRANT SELECT, INSERT, UPDATE ON reconciliation_run TO reconciliation_app;
GRANT SELECT, INSERT ON discrepancy, outbox_event TO reconciliation_app;
-- The only mutable fact about a discrepancy is that the freeze was confirmed.
GRANT UPDATE (wallet_frozen) ON discrepancy TO reconciliation_app;

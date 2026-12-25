-- S14: the board of each event in a book, every change of it, command receipts and facts. A board revision only
-- grows; history, receipts and facts are kept.
CREATE TABLE event_board (
    tenant_id       uuid        NOT NULL,
    book_id         uuid        NOT NULL,
    event_id        uuid        NOT NULL,
    intent          text        NOT NULL DEFAULT 'OFF_BOARD' CHECK (intent IN ('ON_BOARD', 'OFF_BOARD')),
    revision        bigint      NOT NULL DEFAULT 0,
    sporting_status text,
    owner_revision  integer     NOT NULL DEFAULT 0,
    observed_at     timestamptz,
    PRIMARY KEY (tenant_id, book_id, event_id),
    CONSTRAINT event_board_authority CHECK (
        intent = 'OFF_BOARD' OR (sporting_status IS NOT NULL AND observed_at IS NOT NULL))
);

CREATE TABLE event_board_change (
    tenant_id       uuid        NOT NULL,
    book_id         uuid        NOT NULL,
    event_id        uuid        NOT NULL,
    revision        bigint      NOT NULL,
    intent          text        NOT NULL,
    sporting_status text,
    owner_revision  integer     NOT NULL,
    actor           text        NOT NULL,
    reason          text        NOT NULL,
    recorded_at     timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id, event_id, revision)
);

CREATE TABLE command_receipt (
    tenant_id    uuid     NOT NULL,
    book_id      uuid     NOT NULL,
    command_key  text     NOT NULL,
    payload_hash char(64) NOT NULL,
    response     text,
    PRIMARY KEY (tenant_id, book_id, command_key)
);

CREATE TABLE outbox_event (
    event_id          uuid        PRIMARY KEY,
    sequence          bigint      GENERATED ALWAYS AS IDENTITY,
    event_type        text        NOT NULL,
    schema_version    integer     NOT NULL,
    aggregate_type    text        NOT NULL,
    aggregate_id      uuid        NOT NULL,
    aggregate_version bigint      NOT NULL,
    tenant_id         uuid        NOT NULL,
    book_id           uuid        NOT NULL,
    correlation_id    text,
    producer          text        NOT NULL,
    payload           jsonb       NOT NULL,
    recorded_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT outbox_event_natural_key UNIQUE (aggregate_id, event_type, aggregate_version)
);

CREATE FUNCTION publication_refuse_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% of % is refused: publication records are kept', TG_OP, TG_TABLE_NAME;
END $$;

CREATE FUNCTION publication_guard_board() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.revision < OLD.revision OR NEW.owner_revision < OLD.owner_revision THEN
        RAISE EXCEPTION 'a board revision never goes back';
    END IF;
    IF OLD.sporting_status IN ('ENDED', 'CANCELLED', 'ABANDONED')
        AND NEW.sporting_status IS DISTINCT FROM OLD.sporting_status THEN
        RAISE EXCEPTION 'a finished event stays finished';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER event_board_guard BEFORE UPDATE ON event_board
    FOR EACH ROW EXECUTE FUNCTION publication_guard_board();
CREATE TRIGGER event_board_keep BEFORE DELETE ON event_board
    FOR EACH ROW EXECUTE FUNCTION publication_refuse_change();
CREATE TRIGGER event_board_change_keep BEFORE UPDATE OR DELETE ON event_board_change
    FOR EACH ROW EXECUTE FUNCTION publication_refuse_change();
CREATE TRIGGER outbox_event_keep BEFORE UPDATE OR DELETE ON outbox_event
    FOR EACH ROW EXECUTE FUNCTION publication_refuse_change();

GRANT SELECT, INSERT ON event_board, event_board_change, command_receipt, outbox_event TO market_publication_app;
GRANT UPDATE (intent, revision, sporting_status, owner_revision, observed_at) ON event_board
    TO market_publication_app;
GRANT UPDATE (response) ON command_receipt TO market_publication_app;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO market_publication_backup, market_publication_ro;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO market_publication_backup;

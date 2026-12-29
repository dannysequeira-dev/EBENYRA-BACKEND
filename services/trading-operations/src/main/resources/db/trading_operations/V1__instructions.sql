-- S13: trader instructions, their markets, every state they had and their facts. Only an open instruction changes,
-- once, to its decision; everything else is append-only.
CREATE TABLE trading_instruction (
    id              uuid        PRIMARY KEY,
    sequence        bigint      GENERATED ALWAYS AS IDENTITY UNIQUE,
    tenant_id       uuid        NOT NULL,
    book_id         uuid        NOT NULL,
    idempotency_key text        NOT NULL,
    state           text        NOT NULL CHECK (state IN ('RECEIVED', 'CALCULATED', 'REJECTED')),
    received_at     timestamptz NOT NULL,
    content         json        NOT NULL,
    refusal_code    text,
    generation_id   uuid,
    prices          json,
    decided_at      timestamptz,
    CONSTRAINT trading_instruction_decision CHECK (
        (state = 'RECEIVED') = (decided_at IS NULL)
        AND (state = 'REJECTED') = (refusal_code IS NOT NULL)
        AND (state = 'CALCULATED') = (generation_id IS NOT NULL AND prices IS NOT NULL)),
    CONSTRAINT trading_instruction_key UNIQUE (tenant_id, book_id, idempotency_key)
);

CREATE TABLE trading_instruction_market (
    tenant_id      uuid NOT NULL,
    book_id        uuid NOT NULL,
    market_id      uuid NOT NULL,
    instruction_id uuid NOT NULL REFERENCES trading_instruction (id),
    PRIMARY KEY (tenant_id, book_id, market_id, instruction_id)
);

CREATE TABLE trading_transition (
    instruction_id uuid        NOT NULL REFERENCES trading_instruction (id),
    state          text        NOT NULL,
    code           text,
    actor          text        NOT NULL,
    correlation_id text,
    recorded_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (instruction_id, state)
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

CREATE FUNCTION trading_refuse_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% of % is refused: trading records are kept', TG_OP, TG_TABLE_NAME;
END $$;

CREATE FUNCTION trading_guard_decision() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.state <> 'RECEIVED' OR NEW.state = 'RECEIVED'
        OR (NEW.id, NEW.tenant_id, NEW.book_id, NEW.idempotency_key, NEW.received_at, NEW.content::text)
            IS DISTINCT FROM
            (OLD.id, OLD.tenant_id, OLD.book_id, OLD.idempotency_key, OLD.received_at, OLD.content::text) THEN
        RAISE EXCEPTION 'an instruction is decided once';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER trading_instruction_guard BEFORE UPDATE ON trading_instruction
    FOR EACH ROW EXECUTE FUNCTION trading_guard_decision();
CREATE TRIGGER trading_instruction_keep BEFORE DELETE ON trading_instruction
    FOR EACH ROW EXECUTE FUNCTION trading_refuse_change();
CREATE TRIGGER trading_instruction_market_keep BEFORE UPDATE OR DELETE ON trading_instruction_market
    FOR EACH ROW EXECUTE FUNCTION trading_refuse_change();
CREATE TRIGGER trading_transition_keep BEFORE UPDATE OR DELETE ON trading_transition
    FOR EACH ROW EXECUTE FUNCTION trading_refuse_change();
CREATE TRIGGER outbox_event_keep BEFORE UPDATE OR DELETE ON outbox_event
    FOR EACH ROW EXECUTE FUNCTION trading_refuse_change();

CREATE TRIGGER trading_instruction_no_truncate BEFORE TRUNCATE ON trading_instruction
    FOR EACH STATEMENT EXECUTE FUNCTION trading_refuse_change();
CREATE TRIGGER trading_transition_no_truncate BEFORE TRUNCATE ON trading_transition
    FOR EACH STATEMENT EXECUTE FUNCTION trading_refuse_change();

CREATE TRIGGER trading_instruction_market_no_truncate BEFORE TRUNCATE ON trading_instruction_market
    FOR EACH STATEMENT EXECUTE FUNCTION trading_refuse_change();
CREATE TRIGGER outbox_event_no_truncate BEFORE TRUNCATE ON outbox_event
    FOR EACH STATEMENT EXECUTE FUNCTION trading_refuse_change();

GRANT SELECT, INSERT ON trading_instruction, trading_instruction_market, trading_transition, outbox_event
    TO trading_operations_app;
GRANT UPDATE (state, refusal_code, generation_id, prices, decided_at) ON trading_instruction TO trading_operations_app;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO trading_operations_backup, trading_operations_ro;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO trading_operations_backup;

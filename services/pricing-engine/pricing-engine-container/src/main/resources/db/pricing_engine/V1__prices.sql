-- S12: versioned policies and immutable price batches. Only the pointer of a market in a profile moves, one version
-- at a time; policies, commands, batches, refusals and facts are kept.
CREATE TABLE pricing_policy (
    tenant_id   uuid        NOT NULL,
    book_id     uuid        NOT NULL,
    version     bigint      NOT NULL CHECK (version > 0),
    content     json        NOT NULL,
    actor       text        NOT NULL,
    reason      text        NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id, version)
);

CREATE TABLE price_command (
    tenant_id     uuid        NOT NULL,
    book_id       uuid        NOT NULL,
    command_key   text        NOT NULL,
    request_hash  char(64)    NOT NULL,
    generation_id uuid        NOT NULL UNIQUE,
    actor         text        NOT NULL,
    reason        text        NOT NULL,
    recorded_at   timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id, command_key)
);

CREATE TABLE price_batch (
    tenant_id     uuid        NOT NULL,
    book_id       uuid        NOT NULL,
    profile_id    uuid        NOT NULL,
    market_id     uuid        NOT NULL,
    version       bigint      NOT NULL CHECK (version > 0),
    generation_id uuid        NOT NULL REFERENCES price_command (generation_id),
    ordinal       bigint      GENERATED ALWAYS AS IDENTITY,
    content       json        NOT NULL,
    recorded_at   timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id, profile_id, market_id, version)
);

CREATE INDEX price_batch_generation ON price_batch (generation_id, ordinal);

CREATE TABLE price_pointer (
    tenant_id  uuid   NOT NULL,
    book_id    uuid   NOT NULL,
    profile_id uuid   NOT NULL,
    market_id  uuid   NOT NULL,
    version    bigint NOT NULL CHECK (version > 0),
    PRIMARY KEY (tenant_id, book_id, profile_id, market_id),
    -- Checked at commit: the pointer moves before the batch of the same transaction is written.
    FOREIGN KEY (tenant_id, book_id, profile_id, market_id, version)
        REFERENCES price_batch (tenant_id, book_id, profile_id, market_id, version) DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE price_refusal (
    id          uuid        PRIMARY KEY,
    tenant_id   uuid        NOT NULL,
    book_id     uuid        NOT NULL,
    command_key text        NOT NULL,
    market_id   uuid,
    actor       text        NOT NULL,
    code        text        NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT now()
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

CREATE FUNCTION price_refuse_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% of % is refused: price history is kept', TG_OP, TG_TABLE_NAME;
END $$;

CREATE FUNCTION price_guard_pointer() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.version <> OLD.version + 1
        OR (NEW.tenant_id, NEW.book_id, NEW.profile_id, NEW.market_id)
            IS DISTINCT FROM (OLD.tenant_id, OLD.book_id, OLD.profile_id, OLD.market_id) THEN
        RAISE EXCEPTION 'a price pointer moves one version forward';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER price_pointer_guard BEFORE UPDATE ON price_pointer
    FOR EACH ROW EXECUTE FUNCTION price_guard_pointer();
CREATE TRIGGER price_pointer_keep BEFORE DELETE ON price_pointer
    FOR EACH ROW EXECUTE FUNCTION price_refuse_change();
CREATE TRIGGER pricing_policy_keep BEFORE UPDATE OR DELETE ON pricing_policy
    FOR EACH ROW EXECUTE FUNCTION price_refuse_change();
CREATE TRIGGER price_command_keep BEFORE UPDATE OR DELETE ON price_command
    FOR EACH ROW EXECUTE FUNCTION price_refuse_change();
CREATE TRIGGER price_batch_keep BEFORE UPDATE OR DELETE ON price_batch
    FOR EACH ROW EXECUTE FUNCTION price_refuse_change();
CREATE TRIGGER price_refusal_keep BEFORE UPDATE OR DELETE ON price_refusal
    FOR EACH ROW EXECUTE FUNCTION price_refuse_change();
CREATE TRIGGER outbox_event_keep BEFORE UPDATE OR DELETE ON outbox_event
    FOR EACH ROW EXECUTE FUNCTION price_refuse_change();

GRANT SELECT, INSERT ON pricing_policy, price_command, price_batch, price_pointer, price_refusal, outbox_event
    TO pricing_engine_app;
GRANT UPDATE (version) ON price_pointer TO pricing_engine_app;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO pricing_engine_backup, pricing_engine_ro;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO pricing_engine_backup;

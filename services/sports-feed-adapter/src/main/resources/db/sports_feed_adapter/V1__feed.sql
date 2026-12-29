-- S08: versioned mappings, stream positions, accepted receipts and refusals. Mappings, receipts, refusals and facts
-- are kept; a stream position only moves forward.
CREATE TABLE feed_mapping (
    tenant_id          uuid        NOT NULL,
    book_id            uuid        NOT NULL,
    provider_id        text        NOT NULL,
    stream_id          text        NOT NULL,
    external_event_id  text        NOT NULL,
    external_market_id text        NOT NULL,
    version            integer     NOT NULL CHECK (version > 0),
    content            json        NOT NULL,
    actor              text        NOT NULL,
    reason             text        NOT NULL,
    recorded_at        timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id, provider_id, stream_id, external_event_id, external_market_id, version)
);

CREATE TABLE feed_stream (
    tenant_id     uuid    NOT NULL,
    book_id       uuid    NOT NULL,
    provider_id   text    NOT NULL,
    stream_id     text    NOT NULL,
    last_sequence bigint  NOT NULL DEFAULT 0,
    cursor        text,
    gap_through   bigint  NOT NULL DEFAULT 0,
    revision      bigint  NOT NULL DEFAULT 0,
    PRIMARY KEY (tenant_id, book_id, provider_id, stream_id)
);

CREATE TABLE feed_receipt (
    id          uuid        PRIMARY KEY,
    tenant_id   uuid        NOT NULL,
    book_id     uuid        NOT NULL,
    provider_id text        NOT NULL,
    stream_id   text        NOT NULL,
    message_id  text        NOT NULL,
    sequence    bigint      NOT NULL,
    external_event_id  text NOT NULL,
    external_market_id text NOT NULL,
    market_id   uuid        NOT NULL,
    received_at timestamptz NOT NULL,
    expires_at  timestamptz NOT NULL,
    content     json        NOT NULL,
    CONSTRAINT feed_receipt_identity UNIQUE (tenant_id, book_id, provider_id, stream_id, message_id)
);

CREATE INDEX feed_receipt_market ON feed_receipt (tenant_id, book_id, market_id, received_at DESC);
CREATE INDEX feed_receipt_latest ON feed_receipt
    (tenant_id, book_id, provider_id, stream_id, external_event_id, external_market_id, sequence);
CREATE INDEX feed_receipt_quota ON feed_receipt (tenant_id, book_id, provider_id, received_at);

CREATE TABLE feed_refusal (
    tenant_id    uuid        NOT NULL,
    book_id      uuid        NOT NULL,
    provider_id  text        NOT NULL,
    stream_id    text        NOT NULL,
    message_id   text        NOT NULL,
    payload_hash char(64)    NOT NULL,
    code         text        NOT NULL,
    recorded_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id, provider_id, stream_id, message_id, payload_hash, code)
);

CREATE INDEX feed_refusal_recent ON feed_refusal (tenant_id, book_id, provider_id, recorded_at);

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

CREATE FUNCTION feed_refuse_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% of % is refused: feed evidence is kept', TG_OP, TG_TABLE_NAME;
END $$;

CREATE FUNCTION feed_guard_stream() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.last_sequence < OLD.last_sequence OR NEW.revision < OLD.revision
        OR NEW.gap_through < OLD.gap_through THEN
        RAISE EXCEPTION 'a stream position never goes back';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER feed_stream_guard BEFORE UPDATE ON feed_stream
    FOR EACH ROW EXECUTE FUNCTION feed_guard_stream();
CREATE TRIGGER feed_stream_keep BEFORE DELETE ON feed_stream
    FOR EACH ROW EXECUTE FUNCTION feed_refuse_change();
CREATE TRIGGER feed_mapping_keep BEFORE UPDATE OR DELETE ON feed_mapping
    FOR EACH ROW EXECUTE FUNCTION feed_refuse_change();
CREATE TRIGGER feed_receipt_keep BEFORE UPDATE OR DELETE ON feed_receipt
    FOR EACH ROW EXECUTE FUNCTION feed_refuse_change();
CREATE TRIGGER feed_refusal_keep BEFORE UPDATE OR DELETE ON feed_refusal
    FOR EACH ROW EXECUTE FUNCTION feed_refuse_change();
CREATE TRIGGER outbox_event_keep BEFORE UPDATE OR DELETE ON outbox_event
    FOR EACH ROW EXECUTE FUNCTION feed_refuse_change();

GRANT SELECT, INSERT ON feed_mapping, feed_stream, feed_receipt, feed_refusal, outbox_event
    TO sports_feed_adapter_app;
GRANT UPDATE (last_sequence, cursor, gap_through, revision) ON feed_stream TO sports_feed_adapter_app;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO sports_feed_adapter_backup, sports_feed_adapter_ro;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO sports_feed_adapter_backup;

-- S14: the inbox of the facts it consumes (ADR-028), with the shared inbox schema.
-- The private inbox of a consumer (ADR-024 D3, RB-7). A consuming service copies these statements into a forward
-- migration of its own database and grants its runtime role exactly:
--   GRANT SELECT, INSERT, UPDATE (deliveries) ON inbox_message;
--   GRANT SELECT, INSERT ON inbox_conflict;
-- Nothing is deleted. A quarantined aggregate is left by rebuilding the projection from the owner's snapshot under
-- a new consumer generation, which keeps the evidence of the old one.
CREATE TABLE inbox_message (
    consumer          text        NOT NULL,
    event_id          uuid        NOT NULL,
    producer          text        NOT NULL,
    aggregate_id      uuid        NOT NULL,
    fact_slot         text        NOT NULL,
    aggregate_version bigint      NOT NULL,
    content_hash      text        NOT NULL,
    deliveries        bigint      NOT NULL DEFAULT 1,
    received_at       timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, event_id),
    CONSTRAINT inbox_message_natural_key UNIQUE (consumer, producer, aggregate_id, fact_slot, aggregate_version)
);

-- Evidence of a fact that was not applied: its content contradicts an accepted one, or its aggregate is already
-- quarantined. An aggregate with a row here applies nothing further until an operator has rebuilt it.
CREATE TABLE inbox_conflict (
    consumer          text        NOT NULL,
    event_id          uuid        NOT NULL,
    content_hash      text        NOT NULL,
    producer          text        NOT NULL,
    aggregate_id      uuid        NOT NULL,
    fact_slot         text        NOT NULL,
    aggregate_version bigint      NOT NULL,
    content           text        NOT NULL,
    detected_at       timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, event_id, content_hash)
);

CREATE INDEX inbox_conflict_aggregate ON inbox_conflict (consumer, producer, aggregate_id);

CREATE FUNCTION inbox_keep_evidence() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END $$;

CREATE TRIGGER inbox_conflict_append_only BEFORE UPDATE OR DELETE ON inbox_conflict
    FOR EACH ROW EXECUTE FUNCTION inbox_keep_evidence();
CREATE TRIGGER inbox_conflict_no_truncate BEFORE TRUNCATE ON inbox_conflict
    FOR EACH STATEMENT EXECUTE FUNCTION inbox_keep_evidence();

GRANT SELECT, INSERT, UPDATE (deliveries) ON inbox_message TO market_publication_app;
GRANT SELECT, INSERT ON inbox_conflict TO market_publication_app;
GRANT SELECT ON inbox_message, inbox_conflict TO market_publication_backup, market_publication_ro;

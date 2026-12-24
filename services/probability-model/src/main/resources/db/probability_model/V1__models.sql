-- S11: versioned synthetic models. The content of a version never changes; its state only moves forward; history,
-- receipts and facts are kept.
CREATE TABLE model (
    id             uuid        PRIMARY KEY,
    tenant_id      uuid        NOT NULL,
    book_id        uuid        NOT NULL,
    name           text        NOT NULL,
    latest_version integer     NOT NULL,
    created_by     text        NOT NULL,
    created_at     timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE model_version (
    id            uuid     PRIMARY KEY,
    model_id      uuid     NOT NULL REFERENCES model (id),
    number        integer  NOT NULL CHECK (number > 0),
    state         text     NOT NULL CHECK (state IN ('DRAFT', 'VALIDATED', 'APPROVED', 'RETIRED')),
    revision      bigint   NOT NULL,
    coverage      json     NOT NULL,
    distribution  json     NOT NULL,
    assumptions   text     NOT NULL,
    source        text     NOT NULL,
    artifact_hash char(64) NOT NULL,
    UNIQUE (model_id, number)
);

CREATE TABLE model_history (
    version_id  uuid        NOT NULL REFERENCES model_version (id),
    revision    bigint      NOT NULL,
    action      text        NOT NULL,
    actor       text        NOT NULL,
    reason      text        NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (version_id, revision)
);

CREATE TABLE command_receipt (
    tenant_id    uuid        NOT NULL,
    book_id      uuid        NOT NULL,
    command_key  text        NOT NULL,
    payload_hash char(64)    NOT NULL,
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

CREATE FUNCTION model_refuse() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% of % is refused: model history is kept', TG_OP, TG_TABLE_NAME;
END $$;

CREATE FUNCTION model_guard_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF to_jsonb(NEW) - 'state' - 'revision' IS DISTINCT FROM to_jsonb(OLD) - 'state' - 'revision' THEN
        RAISE EXCEPTION 'the content of model version % never changes', OLD.id;
    END IF;
    IF NEW.revision <> OLD.revision + 1 OR NOT (
        (OLD.state = 'DRAFT' AND NEW.state IN ('VALIDATED', 'RETIRED'))
        OR (OLD.state = 'VALIDATED' AND NEW.state IN ('APPROVED', 'RETIRED'))
        OR (OLD.state = 'APPROVED' AND NEW.state = 'RETIRED')) THEN
        RAISE EXCEPTION 'model version % cannot move from % to %', OLD.id, OLD.state, NEW.state;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER model_version_guard BEFORE UPDATE ON model_version
    FOR EACH ROW EXECUTE FUNCTION model_guard_version();
CREATE TRIGGER model_version_keep BEFORE DELETE ON model_version
    FOR EACH ROW EXECUTE FUNCTION model_refuse();
CREATE TRIGGER model_history_keep BEFORE UPDATE OR DELETE ON model_history
    FOR EACH ROW EXECUTE FUNCTION model_refuse();
CREATE TRIGGER outbox_event_keep BEFORE UPDATE OR DELETE ON outbox_event
    FOR EACH ROW EXECUTE FUNCTION model_refuse();

GRANT SELECT, INSERT ON model, model_version, model_history, command_receipt, outbox_event TO probability_model_app;
GRANT UPDATE (latest_version) ON model TO probability_model_app;
GRANT UPDATE (state, revision) ON model_version TO probability_model_app;
GRANT UPDATE (response) ON command_receipt TO probability_model_app;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO probability_model_backup, probability_model_ro;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO probability_model_backup;

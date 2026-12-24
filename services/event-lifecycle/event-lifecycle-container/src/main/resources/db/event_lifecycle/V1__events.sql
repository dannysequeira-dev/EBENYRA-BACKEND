-- S07 event-lifecycle: canonical fixtures, their append-only revisions and links, command receipts and facts.

CREATE TABLE event (
    id                uuid        PRIMARY KEY,
    tenant_id         uuid        NOT NULL,
    fixture_key       text        NOT NULL CHECK (fixture_key ~ '^[A-Za-z0-9._:-]{1,120}$'),
    sport_id          uuid        NOT NULL,
    competition_id    uuid        NOT NULL,
    season_id         uuid        NOT NULL,
    status            text        NOT NULL CHECK (status IN ('DRAFT', 'SCHEDULED', 'POSTPONED', 'IN_PROGRESS',
                                      'SUSPENDED', 'ENDED', 'CANCELLED', 'ABANDONED')),
    scheduled_start   timestamptz NOT NULL,
    revision          integer     NOT NULL CHECK (revision >= 1),
    status_changed_at timestamptz NOT NULL,
    source            text        NOT NULL CHECK (source = 'MANUAL'),
    UNIQUE (tenant_id, fixture_key),
    UNIQUE (tenant_id, id)
);

-- The list contract orders by scheduled start and identity. These serve the status filtered lists in that order.
CREATE INDEX event_by_start ON event (tenant_id, scheduled_start, id);
CREATE INDEX event_by_status ON event (tenant_id, status, scheduled_start, id);
CREATE INDEX event_by_sport ON event (tenant_id, sport_id, status, scheduled_start, id);
CREATE INDEX event_by_competition ON event (tenant_id, competition_id, status, scheduled_start, id);
CREATE INDEX event_by_season ON event (tenant_id, season_id, status, scheduled_start, id);

CREATE TABLE event_revision (
    event_id                 uuid        NOT NULL REFERENCES event (id),
    revision                 integer     NOT NULL CHECK (revision >= 1),
    facts                    text        NOT NULL,
    previous_status          text,
    previous_scheduled_start timestamptz,
    actor                    text        NOT NULL,
    reason                   text        NOT NULL,
    recorded_at              timestamptz NOT NULL,
    document                 jsonb       NOT NULL,
    PRIMARY KEY (event_id, revision)
);

CREATE TABLE event_relationship (
    id          uuid        PRIMARY KEY,
    tenant_id   uuid        NOT NULL,
    type        text        NOT NULL CHECK (type IN ('PARENT_CHILD', 'RELATED', 'FAMILY_MEMBER')),
    source_id   uuid        NOT NULL,
    target_id   uuid        NOT NULL,
    actor       text        NOT NULL,
    reason      text        NOT NULL,
    recorded_at timestamptz NOT NULL,
    CHECK (source_id <> target_id),
    UNIQUE (tenant_id, type, source_id, target_id),
    -- Both ends are fixtures of the same tenant.
    FOREIGN KEY (tenant_id, source_id) REFERENCES event (tenant_id, id),
    FOREIGN KEY (tenant_id, target_id) REFERENCES event (tenant_id, id)
);

CREATE INDEX event_relationship_target ON event_relationship (tenant_id, type, target_id);

CREATE TABLE command_receipt (
    tenant_id    uuid     NOT NULL,
    command_key  text     NOT NULL,
    request_hash char(64) NOT NULL,
    response     jsonb,
    PRIMARY KEY (tenant_id, command_key)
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
    occurred_at       timestamptz NOT NULL,
    recorded_at       timestamptz NOT NULL DEFAULT clock_timestamp(),
    correlation_id    text,
    causation_id      text        NOT NULL,
    trace_id          text,
    actor             text        NOT NULL,
    producer          text        NOT NULL,
    idempotency_key   text        NOT NULL,
    -- json, not jsonb: the stored text is the text that payload_hash covers.
    payload           json        NOT NULL,
    payload_hash      char(64)    NOT NULL,
    published_at      timestamptz,
    UNIQUE (aggregate_id, event_type, aggregate_version)
);

CREATE FUNCTION event_refuse() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% of % is refused: event history is kept', TG_OP, TG_TABLE_NAME;
END $$;

-- The identity and pinned references of a fixture never change, and each change is the next revision.
CREATE FUNCTION event_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id OR NEW.fixture_key <> OLD.fixture_key
        OR NEW.sport_id <> OLD.sport_id OR NEW.competition_id <> OLD.competition_id
        OR NEW.season_id <> OLD.season_id THEN
        RAISE EXCEPTION 'the identity of event % never changes', OLD.id;
    END IF;
    IF NEW.revision <> OLD.revision + 1 THEN
        RAISE EXCEPTION 'event % changes only to its next revision', OLD.id;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER event_guard BEFORE UPDATE ON event FOR EACH ROW EXECUTE FUNCTION event_guard();
CREATE TRIGGER event_keep BEFORE DELETE ON event FOR EACH ROW EXECUTE FUNCTION event_refuse();
CREATE TRIGGER event_revision_keep BEFORE UPDATE OR DELETE ON event_revision
    FOR EACH ROW EXECUTE FUNCTION event_refuse();
CREATE TRIGGER event_relationship_keep BEFORE UPDATE OR DELETE ON event_relationship
    FOR EACH ROW EXECUTE FUNCTION event_refuse();
CREATE TRIGGER event_no_truncate BEFORE TRUNCATE ON event FOR EACH STATEMENT EXECUTE FUNCTION event_refuse();
CREATE TRIGGER event_revision_no_truncate BEFORE TRUNCATE ON event_revision
    FOR EACH STATEMENT EXECUTE FUNCTION event_refuse();
CREATE TRIGGER event_relationship_no_truncate BEFORE TRUNCATE ON event_relationship
    FOR EACH STATEMENT EXECUTE FUNCTION event_refuse();

-- A claimed key is answered once; its command never changes.
CREATE FUNCTION event_guard_receipt() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.response IS NOT NULL
        OR (NEW.tenant_id, NEW.command_key, NEW.request_hash)
            IS DISTINCT FROM (OLD.tenant_id, OLD.command_key, OLD.request_hash) THEN
        RAISE EXCEPTION 'the receipt of command % never changes', OLD.command_key;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER command_receipt_once BEFORE UPDATE ON command_receipt
    FOR EACH ROW EXECUTE FUNCTION event_guard_receipt();
CREATE TRIGGER command_receipt_no_truncate BEFORE TRUNCATE ON command_receipt
    FOR EACH STATEMENT EXECUTE FUNCTION event_refuse();
CREATE TRIGGER outbox_event_no_truncate BEFORE TRUNCATE ON outbox_event
    FOR EACH STATEMENT EXECUTE FUNCTION event_refuse();

GRANT SELECT, INSERT ON event, event_revision, event_relationship, command_receipt, outbox_event
    TO event_lifecycle_app;
GRANT UPDATE (status, scheduled_start, revision, status_changed_at) ON event TO event_lifecycle_app;
GRANT UPDATE (response) ON command_receipt TO event_lifecycle_app;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO event_lifecycle_backup, event_lifecycle_ro;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO event_lifecycle_backup;

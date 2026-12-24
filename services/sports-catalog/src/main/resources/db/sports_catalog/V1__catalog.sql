-- S06 sports-catalog: canonical identities, their revisions, command receipts and local facts.

CREATE TABLE catalog_entry (
    id              uuid        PRIMARY KEY,
    tenant_id       uuid        NOT NULL,
    kind            text        NOT NULL CHECK (kind IN ('SPORT', 'COMPETITION', 'SEASON', 'PARTICIPANT')),
    parent_id       uuid,
    code            text        NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9_-]{0,63}$'),
    latest_revision integer     NOT NULL CHECK (latest_revision >= 1),
    active_revision integer     NOT NULL CHECK (active_revision >= 0 AND active_revision <= latest_revision),
    version         bigint      NOT NULL CHECK (version >= 1),
    archived_at     timestamptz,
    archived_by     text,
    archive_reason  text,
    CHECK ((kind = 'SPORT') = (parent_id IS NULL)),
    UNIQUE (tenant_id, id),
    -- A parent is always of the same tenant.
    FOREIGN KEY (tenant_id, parent_id) REFERENCES catalog_entry (tenant_id, id)
);

-- One code per parent, per tenant: identity is never deduplicated by name.
CREATE UNIQUE INDEX catalog_entry_code ON catalog_entry
    (tenant_id, kind, (coalesce(parent_id, '00000000-0000-0000-0000-000000000000'::uuid)), code);
CREATE INDEX catalog_entry_list ON catalog_entry (tenant_id, kind, code, id);
CREATE INDEX catalog_entry_children ON catalog_entry (tenant_id, kind, parent_id, code, id);

CREATE TABLE catalog_revision (
    entry_id          uuid        NOT NULL REFERENCES catalog_entry (id),
    revision          integer     NOT NULL CHECK (revision >= 1),
    state             text        NOT NULL CHECK (state IN ('DRAFT', 'ACTIVE')),
    name              text        NOT NULL CHECK (length(name) BETWEEN 1 AND 200),
    definition        jsonb       NOT NULL,
    definition_format integer     NOT NULL CHECK (definition_format = 1),
    created_by        text        NOT NULL,
    reason            text        NOT NULL,
    created_at        timestamptz NOT NULL,
    activated_by      text,
    activation_reason text,
    activated_at      timestamptz,
    PRIMARY KEY (entry_id, revision),
    CHECK ((state = 'ACTIVE') = (activated_at IS NOT NULL))
);

CREATE TABLE command_receipt (
    tenant_id    uuid     NOT NULL,
    command_key  text     NOT NULL,
    request_hash char(64) NOT NULL,
    -- The answer of the command, so that a repeat of it answers the same.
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
    correlation_id    text,
    causation_id      text        NOT NULL,
    trace_id          text,
    actor             text        NOT NULL,
    producer          text        NOT NULL,
    -- json, not jsonb: the stored text is the text that payload_hash covers.
    payload           json        NOT NULL,
    payload_hash      char(64)    NOT NULL,
    recorded_at       timestamptz NOT NULL DEFAULT now(),
    published_at      timestamptz,
    UNIQUE (aggregate_id, event_type, aggregate_version)
);

CREATE FUNCTION catalog_refuse() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% of % is refused: catalog history is kept', TG_OP, TG_TABLE_NAME;
END $$;

-- The identity of an entry never changes, and an archived entry stays archived.
CREATE FUNCTION catalog_guard_entry() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id OR NEW.kind <> OLD.kind
        OR NEW.parent_id IS DISTINCT FROM OLD.parent_id OR NEW.code <> OLD.code THEN
        RAISE EXCEPTION 'the identity of catalog entry % never changes', OLD.id;
    END IF;
    IF OLD.archived_at IS NOT NULL THEN
        RAISE EXCEPTION 'catalog entry % is archived', OLD.id;
    END IF;
    RETURN NEW;
END $$;

-- A draft can only become active; an active revision never changes.
CREATE FUNCTION catalog_guard_revision() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.state = 'ACTIVE' THEN
        RAISE EXCEPTION 'revision % of % is active and never changes', OLD.revision, OLD.entry_id;
    END IF;
    IF NEW.entry_id <> OLD.entry_id OR NEW.revision <> OLD.revision OR NEW.name <> OLD.name
        OR NEW.definition <> OLD.definition OR NEW.created_by <> OLD.created_by OR NEW.reason <> OLD.reason THEN
        RAISE EXCEPTION 'the content of a revision never changes: add a revision';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER catalog_entry_guard BEFORE UPDATE ON catalog_entry
    FOR EACH ROW EXECUTE FUNCTION catalog_guard_entry();
CREATE TRIGGER catalog_entry_keep BEFORE DELETE ON catalog_entry
    FOR EACH ROW EXECUTE FUNCTION catalog_refuse();
CREATE TRIGGER catalog_revision_guard BEFORE UPDATE ON catalog_revision
    FOR EACH ROW EXECUTE FUNCTION catalog_guard_revision();
CREATE TRIGGER catalog_revision_keep BEFORE DELETE ON catalog_revision
    FOR EACH ROW EXECUTE FUNCTION catalog_refuse();
CREATE TRIGGER catalog_entry_no_truncate BEFORE TRUNCATE ON catalog_entry
    FOR EACH STATEMENT EXECUTE FUNCTION catalog_refuse();
CREATE TRIGGER catalog_revision_no_truncate BEFORE TRUNCATE ON catalog_revision
    FOR EACH STATEMENT EXECUTE FUNCTION catalog_refuse();

-- A claimed key is answered once; its command never changes.
CREATE FUNCTION catalog_guard_receipt() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.response IS NOT NULL
        OR (NEW.tenant_id, NEW.command_key, NEW.request_hash)
            IS DISTINCT FROM (OLD.tenant_id, OLD.command_key, OLD.request_hash) THEN
        RAISE EXCEPTION 'the receipt of command % never changes', OLD.command_key;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER command_receipt_once BEFORE UPDATE ON command_receipt
    FOR EACH ROW EXECUTE FUNCTION catalog_guard_receipt();
CREATE TRIGGER command_receipt_no_truncate BEFORE TRUNCATE ON command_receipt
    FOR EACH STATEMENT EXECUTE FUNCTION catalog_refuse();
CREATE TRIGGER outbox_event_no_truncate BEFORE TRUNCATE ON outbox_event
    FOR EACH STATEMENT EXECUTE FUNCTION catalog_refuse();

GRANT SELECT, INSERT ON catalog_entry, catalog_revision, command_receipt, outbox_event TO sports_catalog_app;
GRANT UPDATE (latest_revision, active_revision, version, archived_at, archived_by, archive_reason)
    ON catalog_entry TO sports_catalog_app;
GRANT UPDATE (state, activated_by, activation_reason, activated_at) ON catalog_revision TO sports_catalog_app;
GRANT UPDATE (response) ON command_receipt TO sports_catalog_app;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO sports_catalog_backup, sports_catalog_ro;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO sports_catalog_backup;

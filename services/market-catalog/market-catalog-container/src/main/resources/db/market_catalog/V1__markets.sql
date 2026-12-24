-- S10 market-catalog: versioned types and templates, markets and selections, command receipts and facts.

CREATE TABLE market_definition (
    id              uuid        PRIMARY KEY,
    tenant_id       uuid        NOT NULL,
    kind            text        NOT NULL CHECK (kind IN ('MARKET_TYPE', 'TEMPLATE')),
    code            text        NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9_-]{0,63}$'),
    latest_revision integer     NOT NULL CHECK (latest_revision >= 1),
    active_revision integer     NOT NULL CHECK (active_revision >= 0 AND active_revision <= latest_revision),
    version         bigint      NOT NULL CHECK (version >= 1),
    archived_at     timestamptz,
    archived_by     text,
    archive_reason  text,
    UNIQUE (tenant_id, id)
);
CREATE UNIQUE INDEX market_definition_code ON market_definition (tenant_id, kind, code);

CREATE TABLE market_definition_revision (
    entry_id          uuid        NOT NULL REFERENCES market_definition (id),
    revision          integer     NOT NULL CHECK (revision >= 1),
    state             text        NOT NULL CHECK (state IN ('DRAFT', 'ACTIVE')),
    name              text        NOT NULL CHECK (length(name) BETWEEN 1 AND 200),
    document          jsonb       NOT NULL,
    document_format   integer     NOT NULL CHECK (document_format = 1),
    created_by        text        NOT NULL,
    reason            text        NOT NULL,
    created_at        timestamptz NOT NULL,
    activated_by      text,
    activation_reason text,
    activated_at      timestamptz,
    PRIMARY KEY (entry_id, revision),
    CHECK ((state = 'ACTIVE') = (activated_at IS NOT NULL))
);

CREATE TABLE market (
    id                    uuid    PRIMARY KEY,
    tenant_id             uuid    NOT NULL,
    event_id              uuid    NOT NULL,
    event_revision        integer NOT NULL,
    type_id               uuid    NOT NULL,
    type_revision         integer NOT NULL,
    template_id           uuid    NOT NULL,
    template_revision     integer NOT NULL,
    sport_id              uuid    NOT NULL,
    sport_revision        integer NOT NULL,
    period_code           text    NOT NULL,
    specifiers            jsonb   NOT NULL,
    specifier_key         text    NOT NULL CHECK (length(specifier_key) <= 2000),
    rule_contract_id      text    NOT NULL,
    rule_contract_version integer NOT NULL CHECK (rule_contract_version >= 1),
    state                 text    NOT NULL CHECK (state IN ('DRAFT', 'DEFINED', 'ARCHIVED')),
    revision              integer NOT NULL CHECK (revision >= 1),
    created_by            text    NOT NULL,
    changed_by            text    NOT NULL,
    change_reason         text    NOT NULL,
    -- The full canonical value, not a digest of it.
    CONSTRAINT market_identity UNIQUE (tenant_id, event_id, type_id, period_code, specifier_key),
    FOREIGN KEY (tenant_id, type_id) REFERENCES market_definition (tenant_id, id),
    FOREIGN KEY (tenant_id, template_id) REFERENCES market_definition (tenant_id, id)
);
CREATE INDEX market_by_event ON market (tenant_id, event_id, id);

CREATE TABLE market_selection (
    market_id      uuid    NOT NULL REFERENCES market (id),
    selection_key  text    NOT NULL,
    outcome        text,
    participant_id uuid,
    ordinal        integer NOT NULL,
    PRIMARY KEY (market_id, selection_key),
    CHECK ((outcome IS NULL) <> (participant_id IS NULL))
);

-- Every revision of a market: who made it, why and when. Written with the change, never altered.
CREATE TABLE market_revision (
    market_id       uuid        NOT NULL REFERENCES market (id),
    revision        integer     NOT NULL CHECK (revision >= 1),
    state           text        NOT NULL CHECK (state IN ('DRAFT', 'DEFINED', 'ARCHIVED')),
    actor           text        NOT NULL,
    reason          text        NOT NULL,
    recorded_at     timestamptz NOT NULL,
    selection_count integer     NOT NULL CHECK (selection_count >= 0),
    PRIMARY KEY (market_id, revision)
);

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
    -- Tells apart facts of one type at one version, such as the selections of a market.
    subject           text        NOT NULL,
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
    UNIQUE (aggregate_id, event_type, aggregate_version, subject)
);

CREATE FUNCTION market_refuse() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% of % is refused: market history is kept', TG_OP, TG_TABLE_NAME;
END $$;

CREATE FUNCTION market_guard_definition() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id OR NEW.kind <> OLD.kind OR NEW.code <> OLD.code THEN
        RAISE EXCEPTION 'the identity of definition % never changes', OLD.id;
    END IF;
    IF OLD.archived_at IS NOT NULL THEN
        RAISE EXCEPTION 'definition % is archived', OLD.id;
    END IF;
    RETURN NEW;
END $$;

CREATE FUNCTION market_guard_revision() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.state = 'ACTIVE' THEN
        RAISE EXCEPTION 'revision % of % is active and never changes', OLD.revision, OLD.entry_id;
    END IF;
    IF NEW.entry_id <> OLD.entry_id OR NEW.revision <> OLD.revision OR NEW.name <> OLD.name
        OR NEW.document <> OLD.document THEN
        RAISE EXCEPTION 'the content of a revision never changes: add a revision';
    END IF;
    RETURN NEW;
END $$;

-- What a market means never changes; its state only moves forward.
CREATE FUNCTION market_guard_market() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (NEW.id, NEW.tenant_id, NEW.event_id, NEW.event_revision, NEW.type_id, NEW.type_revision, NEW.template_id,
            NEW.template_revision, NEW.sport_id, NEW.sport_revision, NEW.period_code, NEW.specifiers,
            NEW.specifier_key, NEW.rule_contract_id, NEW.rule_contract_version)
        IS DISTINCT FROM (OLD.id, OLD.tenant_id, OLD.event_id, OLD.event_revision, OLD.type_id, OLD.type_revision,
            OLD.template_id, OLD.template_revision, OLD.sport_id, OLD.sport_revision, OLD.period_code,
            OLD.specifiers, OLD.specifier_key, OLD.rule_contract_id, OLD.rule_contract_version) THEN
        RAISE EXCEPTION 'the meaning of market % never changes', OLD.id;
    END IF;
    IF OLD.state = 'ARCHIVED' OR (OLD.state = 'DEFINED' AND NEW.state <> 'ARCHIVED')
        OR NEW.revision <> OLD.revision + 1 THEN
        RAISE EXCEPTION 'market % does not change that way', OLD.id;
    END IF;
    RETURN NEW;
END $$;

-- A selection is added to a draft, or to a market that the same transaction writes as DEFINED. Never changed.
CREATE FUNCTION market_guard_selection() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    -- The share lock waits for a concurrent definition and then judges the row it left.
    PERFORM 1 FROM market
        WHERE id = NEW.market_id
            AND (state = 'DRAFT' OR (state = 'DEFINED' AND xmin::text::bigint = txid_current() % 4294967296))
        FOR SHARE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'market % takes no further selection', NEW.market_id;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER market_definition_guard BEFORE UPDATE ON market_definition
    FOR EACH ROW EXECUTE FUNCTION market_guard_definition();
CREATE TRIGGER market_definition_keep BEFORE DELETE ON market_definition
    FOR EACH ROW EXECUTE FUNCTION market_refuse();
CREATE TRIGGER market_definition_revision_guard BEFORE UPDATE ON market_definition_revision
    FOR EACH ROW EXECUTE FUNCTION market_guard_revision();
CREATE TRIGGER market_definition_revision_keep BEFORE DELETE ON market_definition_revision
    FOR EACH ROW EXECUTE FUNCTION market_refuse();
CREATE TRIGGER market_guard BEFORE UPDATE ON market FOR EACH ROW EXECUTE FUNCTION market_guard_market();
CREATE TRIGGER market_keep BEFORE DELETE ON market FOR EACH ROW EXECUTE FUNCTION market_refuse();
CREATE TRIGGER market_selection_guard BEFORE INSERT ON market_selection
    FOR EACH ROW EXECUTE FUNCTION market_guard_selection();
CREATE TRIGGER market_selection_keep BEFORE UPDATE OR DELETE ON market_selection
    FOR EACH ROW EXECUTE FUNCTION market_refuse();
CREATE TRIGGER market_revision_keep BEFORE UPDATE OR DELETE ON market_revision
    FOR EACH ROW EXECUTE FUNCTION market_refuse();
CREATE TRIGGER market_revision_no_truncate BEFORE TRUNCATE ON market_revision
    FOR EACH STATEMENT EXECUTE FUNCTION market_refuse();
CREATE TRIGGER market_no_truncate BEFORE TRUNCATE ON market FOR EACH STATEMENT EXECUTE FUNCTION market_refuse();
CREATE TRIGGER market_definition_no_truncate BEFORE TRUNCATE ON market_definition
    FOR EACH STATEMENT EXECUTE FUNCTION market_refuse();
CREATE TRIGGER market_definition_revision_no_truncate BEFORE TRUNCATE ON market_definition_revision
    FOR EACH STATEMENT EXECUTE FUNCTION market_refuse();
CREATE TRIGGER command_receipt_no_truncate BEFORE TRUNCATE ON command_receipt
    FOR EACH STATEMENT EXECUTE FUNCTION market_refuse();
CREATE TRIGGER outbox_event_no_truncate BEFORE TRUNCATE ON outbox_event
    FOR EACH STATEMENT EXECUTE FUNCTION market_refuse();
CREATE TRIGGER market_selection_no_truncate BEFORE TRUNCATE ON market_selection
    FOR EACH STATEMENT EXECUTE FUNCTION market_refuse();

-- A claimed key is answered once; its command never changes.
CREATE FUNCTION market_guard_receipt() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.response IS NOT NULL
        OR (NEW.tenant_id, NEW.command_key, NEW.request_hash)
            IS DISTINCT FROM (OLD.tenant_id, OLD.command_key, OLD.request_hash) THEN
        RAISE EXCEPTION 'the receipt of command % never changes', OLD.command_key;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER command_receipt_once BEFORE UPDATE ON command_receipt
    FOR EACH ROW EXECUTE FUNCTION market_guard_receipt();

GRANT SELECT, INSERT ON market_definition, market_definition_revision, market, market_selection, market_revision,
    command_receipt,
    outbox_event TO market_catalog_app;
GRANT UPDATE (latest_revision, active_revision, version, archived_at, archived_by, archive_reason)
    ON market_definition TO market_catalog_app;
GRANT UPDATE (state, activated_by, activation_reason, activated_at) ON market_definition_revision
    TO market_catalog_app;
GRANT UPDATE (state, revision, changed_by, change_reason) ON market TO market_catalog_app;
GRANT UPDATE (response) ON command_receipt TO market_catalog_app;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO market_catalog_backup, market_catalog_ro;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO market_catalog_backup;

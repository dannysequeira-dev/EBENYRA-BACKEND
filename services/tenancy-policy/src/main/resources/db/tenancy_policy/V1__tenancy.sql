-- S01 tenancy-policy: organization, policies, domains, two-person changes, facts and the chained directory.

-- Trusted extension: the owner of the database may create it. It gives the exclusion constraints an equality on uuid.
CREATE EXTENSION IF NOT EXISTS btree_gist;

-- Written by the owner role only, by the restore procedure. The runtime role reads it.
CREATE TABLE security_epoch (
    id    smallint PRIMARY KEY CHECK (id = 1),
    epoch bigint   NOT NULL CHECK (epoch >= 1)
);
INSERT INTO security_epoch VALUES (1, 1);

CREATE TABLE tenant (
    id              uuid   PRIMARY KEY,
    name            text   NOT NULL CHECK (length(name) BETWEEN 1 AND 200),
    state           text   NOT NULL CHECK (state IN ('PROVISIONING', 'ACTIVE', 'SUSPENDED', 'CLOSED')),
    version         bigint NOT NULL CHECK (version >= 1),
    confirmed_epoch bigint NOT NULL
);

CREATE TABLE operator (
    id        uuid   PRIMARY KEY,
    tenant_id uuid   NOT NULL REFERENCES tenant (id),
    name      text   NOT NULL CHECK (length(name) BETWEEN 1 AND 200),
    state     text   NOT NULL CHECK (state IN ('ACTIVE', 'SUSPENDED', 'CLOSED')),
    version   bigint NOT NULL CHECK (version >= 1),
    UNIQUE (tenant_id, id)
);

-- One player realm for each tenant (ADR-001, the part that S01 needs).
CREATE TABLE realm_reference (
    tenant_id uuid PRIMARY KEY REFERENCES tenant (id),
    realm_id  uuid NOT NULL,
    UNIQUE (tenant_id, realm_id)
);

CREATE TABLE book (
    id                 uuid        PRIMARY KEY,
    tenant_id          uuid        NOT NULL REFERENCES tenant (id),
    name               text        NOT NULL CHECK (length(name) BETWEEN 1 AND 200),
    state              text        NOT NULL CHECK (state IN ('DRAFT', 'ACTIVE', 'SUSPENDED', 'CLOSING', 'CLOSED')),
    version            bigint      NOT NULL CHECK (version >= 1),
    realm_id           uuid,
    first_activated_at timestamptz,
    confirmed_epoch    bigint      NOT NULL,
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, realm_id) REFERENCES realm_reference (tenant_id, realm_id)
);
CREATE INDEX book_by_tenant ON book (tenant_id, id);

CREATE TABLE brand (
    id        uuid   PRIMARY KEY,
    tenant_id uuid   NOT NULL,
    book_id   uuid   NOT NULL,
    name      text   NOT NULL CHECK (length(name) BETWEEN 1 AND 200),
    state     text   NOT NULL CHECK (state IN ('ACTIVE', 'SUSPENDED', 'CLOSED')),
    version   bigint NOT NULL CHECK (version >= 1),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, book_id) REFERENCES book (tenant_id, id)
);

-- An identifier, a tenant and a name (D012-12): no amount, currency or wallet.
CREATE TABLE capital_pool (
    id        uuid PRIMARY KEY,
    tenant_id uuid NOT NULL REFERENCES tenant (id),
    name      text NOT NULL CHECK (length(name) BETWEEN 1 AND 200),
    UNIQUE (tenant_id, id)
);

-- Append-only intervals: a row is added, and the open one is closed once.
CREATE TABLE operator_assignment (
    id          uuid        PRIMARY KEY,
    tenant_id   uuid        NOT NULL,
    book_id     uuid        NOT NULL,
    operator_id uuid        NOT NULL,
    valid_from  timestamptz NOT NULL,
    valid_to    timestamptz CHECK (valid_to >= valid_from),
    recorded_by text        NOT NULL,
    FOREIGN KEY (tenant_id, book_id) REFERENCES book (tenant_id, id),
    FOREIGN KEY (tenant_id, operator_id) REFERENCES operator (tenant_id, id),
    CONSTRAINT operator_assignment_no_overlap
        EXCLUDE USING gist (book_id WITH =, tstzrange(valid_from, valid_to) WITH &&)
);

CREATE TABLE jurisdiction_binding (
    id           uuid        PRIMARY KEY,
    tenant_id    uuid        NOT NULL,
    book_id      uuid        NOT NULL,
    jurisdiction text        NOT NULL CHECK (jurisdiction ~ '^[A-Z][A-Z0-9-]{1,15}$'),
    valid_from   timestamptz NOT NULL,
    valid_to     timestamptz CHECK (valid_to >= valid_from),
    recorded_by  text        NOT NULL,
    FOREIGN KEY (tenant_id, book_id) REFERENCES book (tenant_id, id),
    CONSTRAINT jurisdiction_binding_no_overlap
        EXCLUDE USING gist (book_id WITH =, tstzrange(valid_from, valid_to) WITH &&)
);

CREATE TABLE book_product (
    tenant_id uuid    NOT NULL,
    book_id   uuid    NOT NULL,
    product   text    NOT NULL CHECK (product IN ('sportsbook', 'casino')),
    declared  boolean NOT NULL,
    PRIMARY KEY (book_id, product),
    FOREIGN KEY (tenant_id, book_id) REFERENCES book (tenant_id, id)
);

-- An attestation: who said that a workload's configuration includes the book. S01 cannot verify it.
CREATE TABLE scope_rollout (
    id                     uuid        PRIMARY KEY,
    tenant_id              uuid        NOT NULL,
    book_id                uuid        NOT NULL,
    workload               text        NOT NULL,
    configuration_revision text        NOT NULL,
    attested_by            text        NOT NULL,
    attested_at            timestamptz NOT NULL DEFAULT clock_timestamp(),
    epoch                  bigint      NOT NULL,
    FOREIGN KEY (tenant_id, book_id) REFERENCES book (tenant_id, id)
);
CREATE INDEX scope_rollout_by_book ON scope_rollout (book_id, epoch);

CREATE TABLE book_fence (
    book_id    uuid        PRIMARY KEY,
    tenant_id  uuid        NOT NULL,
    epoch      bigint      NOT NULL,
    version    bigint      NOT NULL CHECK (version >= 1),
    state      text        NOT NULL CHECK (state IN ('OPEN', 'BLOCKED')),
    changed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, book_id) REFERENCES book (tenant_id, id)
);

CREATE TABLE domain_binding (
    id              uuid        PRIMARY KEY,
    tenant_id       uuid        NOT NULL REFERENCES tenant (id),
    host            text        NOT NULL CHECK (host = lower(host) AND length(host) <= 253),
    brand_id        uuid,
    state           text        NOT NULL CHECK (state IN ('PENDING_PROOF', 'VERIFIED', 'FAILING', 'RELEASED')),
    challenge       text        NOT NULL,
    version         bigint      NOT NULL CHECK (version >= 1),
    released_at     timestamptz,
    last_checked_at timestamptz,
    no_answer_since timestamptz,
    outage_since    timestamptz,
    -- Set by the database: when the claim was made (or lost its proof), and whether control was ever shown.
    claimed_at      timestamptz NOT NULL DEFAULT clock_timestamp(),
    verified_at     timestamptz,
    CHECK ((state = 'RELEASED') = (released_at IS NOT NULL)),
    FOREIGN KEY (tenant_id, brand_id) REFERENCES brand (tenant_id, id)
);
-- One proven binding for a normalized host; unproven claims of different tenants do not block each other.
CREATE UNIQUE INDEX domain_binding_live_host ON domain_binding (host) WHERE state IN ('VERIFIED', 'FAILING');
CREATE UNIQUE INDEX domain_binding_live_claim ON domain_binding (tenant_id, host) WHERE state <> 'RELEASED';
CREATE INDEX domain_binding_host ON domain_binding (host, released_at);

CREATE TABLE policy_bundle (
    bundle_key  text PRIMARY KEY,
    level       text NOT NULL CHECK (level IN ('PLATFORM', 'JURISDICTION', 'TENANT', 'OPERATOR', 'BOOK', 'BRAND')),
    tenant_id   uuid,
    operator_id uuid,
    book_id     uuid,
    brand_id    uuid,
    CHECK ((level IN ('PLATFORM', 'JURISDICTION')) = (tenant_id IS NULL)),
    CHECK ((level = 'OPERATOR') = (operator_id IS NOT NULL)),
    CHECK ((level = 'BOOK') = (book_id IS NOT NULL)),
    CHECK ((level = 'BRAND') = (brand_id IS NOT NULL)),
    FOREIGN KEY (tenant_id) REFERENCES tenant (id),
    FOREIGN KEY (tenant_id, operator_id) REFERENCES operator (tenant_id, id),
    FOREIGN KEY (tenant_id, book_id) REFERENCES book (tenant_id, id),
    FOREIGN KEY (tenant_id, brand_id) REFERENCES brand (tenant_id, id)
);

CREATE TABLE policy_version (
    bundle_key   text        NOT NULL REFERENCES policy_bundle (bundle_key),
    number       integer     NOT NULL CHECK (number >= 1),
    tenant_id    uuid,
    state        text        NOT NULL CHECK (state IN ('DRAFT', 'SUBMITTED')),
    digest       char(64)    NOT NULL,
    author       text        NOT NULL,
    reason       text        NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT clock_timestamp(),
    submitted_at timestamptz,
    PRIMARY KEY (bundle_key, number)
);

CREATE TABLE policy_value (
    bundle_key text    NOT NULL,
    number     integer NOT NULL,
    tenant_id  uuid,
    key        text    NOT NULL,
    value      text    NOT NULL,
    PRIMARY KEY (bundle_key, number, key),
    FOREIGN KEY (bundle_key, number) REFERENCES policy_version (bundle_key, number)
);

CREATE TABLE policy_publication (
    bundle_key       text        NOT NULL,
    sequence         integer     NOT NULL CHECK (sequence >= 1),
    number           integer     NOT NULL,
    tenant_id        uuid,
    event            text        NOT NULL CHECK (event IN ('PUBLISHED', 'WITHDRAWN')),
    effective_from   timestamptz NOT NULL,
    recorded_at      timestamptz NOT NULL DEFAULT clock_timestamp(),
    requested_by     text        NOT NULL,
    approved_by      text,
    reason           text        NOT NULL,
    registry_version integer     NOT NULL,
    PRIMARY KEY (bundle_key, sequence),
    CHECK (approved_by IS DISTINCT FROM requested_by),
    CHECK (event <> 'PUBLISHED' OR approved_by IS NOT NULL),
    FOREIGN KEY (bundle_key, number) REFERENCES policy_version (bundle_key, number)
);

-- The live position of a bundle at an instant: one publication for a bundle and instant.
CREATE TABLE policy_live (
    bundle_key     text        NOT NULL,
    effective_from timestamptz NOT NULL,
    number         integer     NOT NULL,
    tenant_id      uuid,
    PRIMARY KEY (bundle_key, effective_from),
    FOREIGN KEY (bundle_key, number) REFERENCES policy_version (bundle_key, number)
);

CREATE TABLE change_request (
    id           uuid        PRIMARY KEY,
    tenant_id    uuid,
    book_id      uuid,
    action       text        NOT NULL,
    content      jsonb       NOT NULL,
    digest       char(64)    NOT NULL,
    requester    text        NOT NULL,
    reason       text        NOT NULL,
    state        text        NOT NULL CHECK (state IN ('PENDING', 'APPROVED', 'REJECTED')),
    epoch        bigint      NOT NULL,
    requested_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    expires_at   timestamptz NOT NULL,
    UNIQUE (id, requester, digest)
);

CREATE TABLE change_decision (
    change_id  uuid        PRIMARY KEY,
    tenant_id  uuid,
    decision   text        NOT NULL CHECK (decision IN ('APPROVE', 'REJECT')),
    requester  text        NOT NULL,
    approver   text        NOT NULL,
    digest     char(64)    NOT NULL,
    reason     text        NOT NULL,
    decided_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT change_decision_two_people CHECK (approver <> requester),
    FOREIGN KEY (change_id, requester, digest) REFERENCES change_request (id, requester, digest)
);

-- The full record of every change, reason included. Facts carry no free text.
CREATE TABLE audit_record (
    id        bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    at        timestamptz NOT NULL DEFAULT clock_timestamp(),
    tenant_id uuid,
    actor     text        NOT NULL,
    operation text        NOT NULL,
    reason    text        NOT NULL,
    outcome   jsonb       NOT NULL
);

CREATE TABLE command_receipt (
    scope        text     NOT NULL,
    tenant_id    uuid,
    command_key  text     NOT NULL,
    request_hash char(64) NOT NULL,
    response     jsonb,
    PRIMARY KEY (scope, command_key)
);

CREATE TABLE outbox_event (
    event_id          uuid        PRIMARY KEY,
    sequence          bigint      GENERATED ALWAYS AS IDENTITY,
    event_type        text        NOT NULL,
    schema_version    integer     NOT NULL,
    aggregate_type    text        NOT NULL,
    aggregate_id      uuid        NOT NULL,
    aggregate_version bigint      NOT NULL,
    tenant_id         uuid,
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

CREATE TABLE directory_head (
    id       smallint PRIMARY KEY CHECK (id = 1),
    epoch    bigint   NOT NULL,
    position bigint   NOT NULL CHECK (position >= 0),
    digest   text     NOT NULL
);
-- Epoch 0: the service opens the first epoch itself, with the whole state.
INSERT INTO directory_head VALUES (1, 0, 0, '');

CREATE TABLE directory_change (
    epoch           bigint   NOT NULL,
    position        bigint   NOT NULL CHECK (position >= 1),
    record_type     text     NOT NULL,
    record_id       uuid     NOT NULL,
    tenant_id       uuid,
    record          json     NOT NULL,
    previous_digest char(64) NOT NULL,
    digest          char(64) NOT NULL,
    PRIMARY KEY (epoch, position)
);
CREATE INDEX directory_change_record ON directory_change (record_type, record_id, epoch, position);

CREATE FUNCTION tenancy_refuse() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% of % is refused: history is kept', TG_OP, TG_TABLE_NAME;
END $$;

-- A realm is fixed once an account may exist.
CREATE FUNCTION tenancy_guard_book() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id THEN
        RAISE EXCEPTION 'a book never changes tenant';
    END IF;
    IF OLD.first_activated_at IS NOT NULL AND (NEW.realm_id IS DISTINCT FROM OLD.realm_id
            OR NEW.first_activated_at IS DISTINCT FROM OLD.first_activated_at) THEN
        RAISE EXCEPTION 'the realm of book % is fixed after its first activation', OLD.id;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER book_guard BEFORE UPDATE ON book FOR EACH ROW EXECUTE FUNCTION tenancy_guard_book();

-- Only an open interval can be closed, once.
CREATE FUNCTION tenancy_guard_interval() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.valid_to IS NOT NULL OR NEW.valid_to IS NULL OR NEW.valid_from <> OLD.valid_from
        OR NEW.book_id <> OLD.book_id OR NEW.tenant_id <> OLD.tenant_id THEN
        RAISE EXCEPTION 'an interval of % is only closed, once', TG_TABLE_NAME;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER operator_assignment_guard BEFORE UPDATE ON operator_assignment
    FOR EACH ROW EXECUTE FUNCTION tenancy_guard_interval();
CREATE TRIGGER jurisdiction_binding_guard BEFORE UPDATE ON jurisdiction_binding
    FOR EACH ROW EXECUTE FUNCTION tenancy_guard_interval();

CREATE FUNCTION tenancy_guard_domain() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.state = 'VERIFIED' AND NEW.verified_at IS NULL THEN
        NEW.verified_at := clock_timestamp();
    ELSIF NEW.state = 'PENDING_PROOF' AND OLD.state <> 'PENDING_PROOF' THEN
        NEW.claimed_at := clock_timestamp();
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER domain_binding_guard BEFORE UPDATE ON domain_binding
    FOR EACH ROW EXECUTE FUNCTION tenancy_guard_domain();

-- The runtime role may lock the epoch row, which needs an update grant; it never changes it.
CREATE FUNCTION tenancy_guard_epoch() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF current_user = 'tenancy_policy_app' THEN
        RAISE EXCEPTION 'the runtime role never changes the security epoch';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER security_epoch_guard BEFORE UPDATE ON security_epoch
    FOR EACH ROW EXECUTE FUNCTION tenancy_guard_epoch();

-- Fences are ordered by (epoch, version) and only move forward.
CREATE FUNCTION tenancy_guard_fence() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (NEW.epoch, NEW.version) <= (OLD.epoch, OLD.version) OR NEW.book_id <> OLD.book_id THEN
        RAISE EXCEPTION 'the fence of book % only moves forward', OLD.book_id;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER book_fence_guard BEFORE UPDATE ON book_fence FOR EACH ROW EXECUTE FUNCTION tenancy_guard_fence();

-- A version is immutable: only its submission changes it, and values are written while it is a draft.
CREATE FUNCTION tenancy_guard_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.state <> 'DRAFT' OR NEW.state <> 'SUBMITTED' OR (NEW.bundle_key, NEW.number, NEW.tenant_id, NEW.digest,
            NEW.author, NEW.reason, NEW.created_at) IS DISTINCT FROM (OLD.bundle_key, OLD.number, OLD.tenant_id,
            OLD.digest, OLD.author, OLD.reason, OLD.created_at) THEN
        RAISE EXCEPTION 'version % of % never changes', OLD.number, OLD.bundle_key;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER policy_version_guard BEFORE UPDATE ON policy_version
    FOR EACH ROW EXECUTE FUNCTION tenancy_guard_version();

CREATE FUNCTION tenancy_guard_value() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM policy_version v
            WHERE v.bundle_key = NEW.bundle_key AND v.number = NEW.number AND v.state = 'DRAFT') THEN
        RAISE EXCEPTION 'version % of % takes no further value', NEW.number, NEW.bundle_key;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER policy_value_guard BEFORE INSERT ON policy_value
    FOR EACH ROW EXECUTE FUNCTION tenancy_guard_value();

-- Defence in depth under the lead time that the application checks: nothing effective is added or removed.
CREATE FUNCTION tenancy_guard_live() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.effective_from < clock_timestamp() + interval '10 seconds' THEN
            RAISE EXCEPTION 'a publication starts in the future';
        END IF;
        RETURN NEW;
    END IF;
    IF OLD.effective_from <= clock_timestamp() THEN
        RAISE EXCEPTION 'an effective publication is never withdrawn';
    END IF;
    RETURN OLD;
END $$;
CREATE TRIGGER policy_live_guard BEFORE INSERT OR DELETE ON policy_live
    FOR EACH ROW EXECUTE FUNCTION tenancy_guard_live();

-- A request is decided once and its content never changes.
CREATE FUNCTION tenancy_guard_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.state <> 'PENDING' OR (NEW.id, NEW.tenant_id, NEW.book_id, NEW.action, NEW.content, NEW.digest,
            NEW.requester, NEW.epoch, NEW.expires_at) IS DISTINCT FROM (OLD.id, OLD.tenant_id, OLD.book_id,
            OLD.action, OLD.content, OLD.digest, OLD.requester, OLD.epoch, OLD.expires_at) THEN
        RAISE EXCEPTION 'change % never changes', OLD.id;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER change_request_guard BEFORE UPDATE ON change_request
    FOR EACH ROW EXECUTE FUNCTION tenancy_guard_change();

CREATE FUNCTION tenancy_guard_receipt() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.response IS NOT NULL
        OR (NEW.scope, NEW.command_key, NEW.request_hash)
            IS DISTINCT FROM (OLD.scope, OLD.command_key, OLD.request_hash) THEN
        RAISE EXCEPTION 'the receipt of command % never changes', OLD.command_key;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER command_receipt_once BEFORE UPDATE ON command_receipt
    FOR EACH ROW EXECUTE FUNCTION tenancy_guard_receipt();

CREATE FUNCTION tenancy_guard_head() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    -- Forward within an epoch only over records that exist, one for every position in between.
    IF NOT ((NEW.epoch = OLD.epoch AND NEW.position > OLD.position
                AND (SELECT count(*) FROM directory_change c WHERE c.epoch = NEW.epoch
                    AND c.position > OLD.position AND c.position <= NEW.position) = NEW.position - OLD.position)
            OR (NEW.epoch > OLD.epoch AND NEW.position = 0)) THEN
        RAISE EXCEPTION 'the directory head only moves forward';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER directory_head_guard BEFORE UPDATE ON directory_head
    FOR EACH ROW EXECUTE FUNCTION tenancy_guard_head();

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['operator_assignment', 'jurisdiction_binding', 'scope_rollout', 'policy_bundle',
        'policy_version', 'policy_value', 'policy_publication', 'change_request', 'change_decision', 'audit_record',
        'command_receipt', 'outbox_event', 'directory_change', 'tenant', 'operator', 'book', 'brand',
        'realm_reference', 'domain_binding', 'book_fence']
    LOOP
        EXECUTE format('CREATE TRIGGER %I BEFORE DELETE ON %I FOR EACH ROW EXECUTE FUNCTION tenancy_refuse()',
            t || '_keep', t);
        EXECUTE format(
            'CREATE TRIGGER %I BEFORE TRUNCATE ON %I FOR EACH STATEMENT EXECUTE FUNCTION tenancy_refuse()',
            t || '_no_truncate', t);
    END LOOP;

    -- Row-level security, a second layer under the predicates of the queries (ADR-008). The runtime role sees the
    -- rows of the tenant that its transaction names, or all of them in platform mode; with no name it sees none.
    -- Rows without tenant (platform and jurisdiction policy) are read in any named mode and written in platform mode.
    -- The backup and read-only roles see everything, so that pg_dump --enable-row-security dumps the whole table.
    FOREACH t IN ARRAY ARRAY['tenant', 'operator', 'book', 'brand', 'capital_pool', 'realm_reference',
        'operator_assignment', 'jurisdiction_binding', 'book_product', 'scope_rollout', 'book_fence',
        'domain_binding', 'policy_bundle', 'policy_version', 'policy_value', 'policy_publication', 'policy_live',
        'change_request', 'change_decision', 'audit_record', 'command_receipt', 'outbox_event', 'directory_change']
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format($p$CREATE POLICY tenant_scope ON %I TO tenancy_policy_app
            USING (current_setting('ebenyra.tenant', true) = 'platform'
                OR (%s IS NULL AND coalesce(current_setting('ebenyra.tenant', true), '') <> '')
                OR %s::text = current_setting('ebenyra.tenant', true))
            WITH CHECK (current_setting('ebenyra.tenant', true) = 'platform'
                OR %s::text = current_setting('ebenyra.tenant', true))$p$,
            t,
            CASE WHEN t = 'tenant' THEN 'id' ELSE 'tenant_id' END,
            CASE WHEN t = 'tenant' THEN 'id' ELSE 'tenant_id' END,
            CASE WHEN t = 'tenant' THEN 'id' ELSE 'tenant_id' END);
        -- A tenant sees the rows without tenant; it removes none of them.
        EXECUTE format($p$CREATE POLICY delete_scope ON %I AS RESTRICTIVE FOR DELETE TO tenancy_policy_app
            USING (current_setting('ebenyra.tenant', true) = 'platform'
                OR %s::text = current_setting('ebenyra.tenant', true))$p$,
            t,
            CASE WHEN t = 'tenant' THEN 'id' ELSE 'tenant_id' END);
        EXECUTE format(
            'CREATE POLICY full_read ON %I FOR SELECT TO tenancy_policy_backup, tenancy_policy_ro USING (true)', t);
    END LOOP;
END $$;

-- A bundle row is only the identity of a bundle and the row that commands lock: it states no value. A command of a
-- tenant that needs a platform or jurisdiction bundle which nothing has written yet creates that empty row.
CREATE POLICY global_bundle ON policy_bundle FOR INSERT TO tenancy_policy_app
    WITH CHECK (tenant_id IS NULL AND coalesce(current_setting('ebenyra.tenant', true), '') <> '');

GRANT SELECT ON security_epoch TO tenancy_policy_app;
GRANT UPDATE (id) ON security_epoch TO tenancy_policy_app;
GRANT SELECT, INSERT ON tenant, operator, realm_reference, book, brand, capital_pool, operator_assignment,
    jurisdiction_binding, book_product, scope_rollout, book_fence, domain_binding, policy_bundle, policy_version,
    policy_value, policy_publication, policy_live, change_request, change_decision, audit_record, command_receipt,
    outbox_event, directory_change TO tenancy_policy_app;
GRANT SELECT ON directory_head TO tenancy_policy_app;
-- Parent columns are never granted: a row cannot move to another tenant or book.
GRANT UPDATE (state, version, confirmed_epoch) ON tenant TO tenancy_policy_app;
GRANT UPDATE (state, version) ON operator, brand TO tenancy_policy_app;
GRANT UPDATE (state, version, realm_id, first_activated_at, confirmed_epoch) ON book TO tenancy_policy_app;
GRANT UPDATE (valid_to) ON operator_assignment, jurisdiction_binding TO tenancy_policy_app;
GRANT UPDATE (declared) ON book_product TO tenancy_policy_app;
GRANT UPDATE (epoch, version, state, changed_at) ON book_fence TO tenancy_policy_app;
GRANT UPDATE (state, version, released_at, last_checked_at, no_answer_since, outage_since)
    ON domain_binding TO tenancy_policy_app;
-- A row lock needs the right to update a column: the triggers above still refuse any other change.
GRANT UPDATE (level) ON policy_bundle TO tenancy_policy_app;
GRANT UPDATE (state, submitted_at) ON policy_version TO tenancy_policy_app;
GRANT DELETE ON policy_live TO tenancy_policy_app;
GRANT UPDATE (state) ON change_request TO tenancy_policy_app;
GRANT UPDATE (response) ON command_receipt TO tenancy_policy_app;
GRANT UPDATE (epoch, position, digest) ON directory_head TO tenancy_policy_app;

CREATE FUNCTION tenancy_guard_bundle() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'a policy bundle never changes';
END $$;
CREATE TRIGGER policy_bundle_guard BEFORE UPDATE ON policy_bundle
    FOR EACH ROW EXECUTE FUNCTION tenancy_guard_bundle();

GRANT SELECT ON ALL TABLES IN SCHEMA public TO tenancy_policy_backup, tenancy_policy_ro;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO tenancy_policy_backup;

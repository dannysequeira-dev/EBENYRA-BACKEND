-- S03 player-account (Spec 012, C4): the account of a player in a book, its restrictions and history, protective
-- cases, two-person changes, facts, the security epoch and the witness of S02. Nothing here is money, a limit, a KYC
-- result or a protection of another service.

CREATE EXTENSION IF NOT EXISTS btree_gist;

-- Written by the owner role only, by the restore procedure. The runtime role reads and locks it.
CREATE TABLE security_epoch (
    id    smallint PRIMARY KEY CHECK (id = 1),
    epoch bigint   NOT NULL CHECK (epoch >= 1)
);
INSERT INTO security_epoch VALUES (1, 1);

-- The last epoch that was opened, and the head that orders the facts in commit order.
CREATE TABLE account_head (
    id            smallint PRIMARY KEY CHECK (id = 1),
    opened_epoch  bigint   NOT NULL,
    fact_position bigint   NOT NULL
);
INSERT INTO account_head VALUES (1, 1, 0);

-- One row for each identity in a realm of a tenant. Joining, protection, cases, restrictions, closure, lifting and
-- reopening lock it, so that none of them slips past another.
CREATE TABLE subject_guard (
    tenant_id  uuid NOT NULL,
    realm_id   uuid NOT NULL,
    subject_id uuid NOT NULL,
    PRIMARY KEY (tenant_id, realm_id, subject_id)
);

-- One block of account numbers for each book and epoch: start_at + (epoch - 1) * block + next_n.
CREATE TABLE book_number (
    tenant_id uuid   NOT NULL,
    book_id   uuid   NOT NULL,
    epoch     bigint NOT NULL CHECK (epoch >= 1),
    start_at  bigint NOT NULL CHECK (start_at >= 1),
    next_n    bigint NOT NULL CHECK (next_n >= 0),
    PRIMARY KEY (tenant_id, book_id, epoch)
);

CREATE TABLE player_account (
    id            uuid        PRIMARY KEY,
    tenant_id     uuid        NOT NULL,
    book_id       uuid        NOT NULL,
    realm_id      uuid        NOT NULL,
    subject_id    uuid        NOT NULL,
    number        bigint      NOT NULL CHECK (number >= 1),
    state         text        NOT NULL CHECK (state IN ('OPEN', 'RESTRICTED', 'SUSPENDED', 'CLOSED')),
    version       bigint      NOT NULL CHECK (version >= 1),
    opened_epoch  bigint      NOT NULL,
    opened_at     timestamptz NOT NULL,
    closed_by     text        CHECK (closed_by IN ('BY_PLAYER', 'BY_STAFF', 'PROTECTIVE')),
    closed_reason text,
    closed_at     timestamptz,
    CHECK ((state = 'CLOSED') = (closed_by IS NOT NULL)),
    UNIQUE (tenant_id, book_id, subject_id),
    UNIQUE (tenant_id, book_id, number),
    UNIQUE (tenant_id, book_id, id),
    UNIQUE (tenant_id, id)
);
CREATE INDEX player_account_by_subject ON player_account (tenant_id, subject_id);

CREATE TABLE status_change (
    account_id uuid        NOT NULL,
    version    bigint      NOT NULL,
    tenant_id  uuid        NOT NULL,
    book_id    uuid        NOT NULL,
    state      text        NOT NULL,
    cause      text        NOT NULL,
    actor      text        NOT NULL,
    at         timestamptz NOT NULL,
    PRIMARY KEY (account_id, version),
    FOREIGN KEY (tenant_id, book_id, account_id) REFERENCES player_account (tenant_id, book_id, id)
);

CREATE TABLE terms_acceptance (
    account_id    uuid        NOT NULL,
    terms_version text        NOT NULL,
    tenant_id     uuid        NOT NULL,
    book_id       uuid        NOT NULL,
    at            timestamptz NOT NULL,
    PRIMARY KEY (account_id, terms_version),
    FOREIGN KEY (tenant_id, book_id, account_id) REFERENCES player_account (tenant_id, book_id, id)
);

-- A restriction or a suspension. Only the COMMERCIAL class is ever lifted, by two different people (F012-03).
CREATE TABLE account_restriction (
    id               uuid        PRIMARY KEY,
    tenant_id        uuid        NOT NULL,
    book_id          uuid        NOT NULL,
    account_id       uuid        NOT NULL,
    kind             text        NOT NULL CHECK (kind IN ('RESTRICTION', 'SUSPENSION')),
    class            text        NOT NULL CHECK (class IN ('COMMERCIAL', 'COMPLIANCE', 'PROTECTIVE')),
    operations       text        NOT NULL,
    reason_code      text        NOT NULL,
    placed_by        text        NOT NULL,
    placed_at        timestamptz NOT NULL,
    case_id          uuid,
    lifted_at        timestamptz,
    lift_requester   text,
    lift_approver    text,
    FOREIGN KEY (tenant_id, book_id, account_id) REFERENCES player_account (tenant_id, book_id, id),
    CHECK (lifted_at IS NULL OR (class = 'COMMERCIAL' AND lift_requester IS NOT NULL
        AND lift_approver IS NOT NULL AND lift_requester <> lift_approver))
);
CREATE INDEX account_restriction_by_account ON account_restriction (tenant_id, account_id) WHERE lifted_at IS NULL;

-- A player who asked to close while suspended: staff decide, and the closure stays the player's.
CREATE TABLE closure_request (
    account_id   uuid        PRIMARY KEY,
    tenant_id    uuid        NOT NULL,
    book_id      uuid        NOT NULL,
    reason_code  text        NOT NULL,
    requested_at timestamptz NOT NULL,
    FOREIGN KEY (tenant_id, book_id, account_id) REFERENCES player_account (tenant_id, book_id, id)
);

-- A case cannot be ended and a request cannot be declined in this spec (F012-03): there is no column for either.
CREATE TABLE protective_case (
    id          uuid        PRIMARY KEY,
    tenant_id   uuid        NOT NULL,
    realm_id    uuid        NOT NULL,
    subject_id  uuid        NOT NULL,
    reason_code text        NOT NULL,
    opened_by   text        NOT NULL,
    opened_at   timestamptz NOT NULL,
    UNIQUE (tenant_id, id)
);
CREATE INDEX protective_case_by_subject ON protective_case (tenant_id, realm_id, subject_id);

CREATE TABLE protective_request (
    id           uuid        PRIMARY KEY,
    tenant_id    uuid        NOT NULL,
    realm_id     uuid        NOT NULL,
    subject_id   uuid        NOT NULL,
    book_id      uuid        NOT NULL,
    account_id   uuid        NOT NULL,
    requested_at timestamptz NOT NULL,
    case_id      uuid,
    FOREIGN KEY (tenant_id, book_id, account_id) REFERENCES player_account (tenant_id, book_id, id),
    FOREIGN KEY (tenant_id, case_id) REFERENCES protective_case (tenant_id, id)
);
CREATE INDEX protective_request_by_subject ON protective_request (tenant_id, realm_id, subject_id);

CREATE TABLE case_account (
    case_id    uuid        NOT NULL,
    account_id uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    book_id    uuid        NOT NULL,
    state      text        NOT NULL CHECK (state IN ('PENDING', 'RESTRICTED', 'FAILED')),
    failure    text,
    updated_at timestamptz NOT NULL,
    PRIMARY KEY (case_id, account_id),
    FOREIGN KEY (tenant_id, case_id) REFERENCES protective_case (tenant_id, id),
    FOREIGN KEY (tenant_id, book_id, account_id) REFERENCES player_account (tenant_id, book_id, id)
);

-- Identifying values are sealed with a versioned key that is not in the database.
CREATE TABLE profile (
    account_id  uuid        NOT NULL,
    name        text        NOT NULL,
    tenant_id   uuid        NOT NULL,
    book_id     uuid        NOT NULL,
    key_version integer     NOT NULL,
    sealed      bytea       NOT NULL,
    updated_at  timestamptz NOT NULL,
    PRIMARY KEY (account_id, name),
    FOREIGN KEY (tenant_id, book_id, account_id) REFERENCES player_account (tenant_id, book_id, id)
);
CREATE TABLE contact_reference (LIKE profile INCLUDING ALL,
    FOREIGN KEY (tenant_id, book_id, account_id) REFERENCES player_account (tenant_id, book_id, id));
CREATE TABLE external_reference (LIKE profile INCLUDING ALL,
    FOREIGN KEY (tenant_id, book_id, account_id) REFERENCES player_account (tenant_id, book_id, id));

CREATE TABLE preference (
    account_id uuid        NOT NULL,
    name       text        NOT NULL,
    tenant_id  uuid        NOT NULL,
    book_id    uuid        NOT NULL,
    value      text        NOT NULL CHECK (length(value) <= 64),
    updated_at timestamptz NOT NULL,
    PRIMARY KEY (account_id, name),
    FOREIGN KEY (tenant_id, book_id, account_id) REFERENCES player_account (tenant_id, book_id, id)
);

CREATE TABLE private_read (
    id         uuid        PRIMARY KEY,
    tenant_id  uuid        NOT NULL,
    book_id    uuid        NOT NULL,
    account_id uuid        NOT NULL,
    field      text        NOT NULL,
    actor      text        NOT NULL,
    reason     text        NOT NULL,
    at         timestamptz NOT NULL,
    FOREIGN KEY (tenant_id, book_id, account_id) REFERENCES player_account (tenant_id, book_id, id)
);
CREATE INDEX private_read_by_actor ON private_read (tenant_id, actor, at);

CREATE TABLE agent_assignment (
    id         uuid        PRIMARY KEY,
    tenant_id  uuid        NOT NULL,
    book_id    uuid        NOT NULL,
    account_id uuid        NOT NULL,
    agent_ref  text        NOT NULL CHECK (length(agent_ref) BETWEEN 1 AND 100),
    valid_from timestamptz NOT NULL,
    valid_to   timestamptz,
    FOREIGN KEY (tenant_id, book_id, account_id) REFERENCES player_account (tenant_id, book_id, id),
    CHECK (valid_to IS NULL OR valid_to > valid_from),
    EXCLUDE USING gist (account_id WITH =, tstzrange(valid_from, valid_to) WITH &&)
);

CREATE TABLE change_request (
    id           uuid        PRIMARY KEY,
    tenant_id    uuid        NOT NULL,
    book_id      uuid        NOT NULL,
    action       text        NOT NULL
        CHECK (action IN ('LIFTING', 'REOPENING', 'CLOSURE', 'AGENT', 'RECOVERY_RELEASE')),
    account_id   uuid,
    content      text        NOT NULL,
    digest       text        NOT NULL CHECK (digest ~ '^[0-9a-f]{64}$'),
    requester    text        NOT NULL,
    state        text        NOT NULL CHECK (state IN ('PENDING', 'APPROVED', 'REJECTED')),
    epoch        bigint      NOT NULL,
    created_at   timestamptz NOT NULL,
    expires_at   timestamptz NOT NULL
);

CREATE TABLE change_decision (
    change_id             uuid        PRIMARY KEY REFERENCES change_request (id),
    tenant_id             uuid        NOT NULL,
    approver              text        NOT NULL,
    approved              boolean     NOT NULL,
    reason                text        NOT NULL,
    requester_decision_id uuid,
    at                    timestamptz NOT NULL
);

-- The release of the hold of one book in one epoch, by two people.
CREATE TABLE recovery_release (
    tenant_id uuid        NOT NULL,
    book_id   uuid        NOT NULL,
    epoch     bigint      NOT NULL,
    requester text        NOT NULL,
    approver  text        NOT NULL CHECK (approver <> requester),
    at        timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, book_id, epoch)
);

CREATE TABLE audit_record (
    id             uuid        PRIMARY KEY,
    tenant_id      uuid        NOT NULL,
    actor_kind     text        NOT NULL,
    actor          text        NOT NULL,
    operation      text        NOT NULL,
    reason         text        NOT NULL,
    outcome        text        NOT NULL,
    workload       text        NOT NULL,
    decision_id    uuid,
    grant_version  bigint,
    correlation_id text,
    at             timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE command_receipt (
    scope        text  NOT NULL,
    tenant_id    uuid  NOT NULL,
    command_key  text  NOT NULL,
    request_hash text  NOT NULL,
    response     jsonb,
    PRIMARY KEY (scope, command_key)
);

CREATE TABLE outbox_event (
    position          bigint      PRIMARY KEY,
    event_id          uuid        NOT NULL UNIQUE,
    event_type        text        NOT NULL,
    schema_version    integer     NOT NULL,
    aggregate_type    text        NOT NULL,
    aggregate_id      uuid        NOT NULL,
    aggregate_version bigint      NOT NULL,
    tenant_id         uuid        NOT NULL,
    book_id           uuid,
    actor             text        NOT NULL,
    correlation_id    text,
    producer          text        NOT NULL,
    payload           json        NOT NULL,
    payload_hash      text        NOT NULL,
    epoch             bigint      NOT NULL,
    occurred_at       timestamptz NOT NULL DEFAULT now(),
    UNIQUE (aggregate_id, event_type, aggregate_version, epoch)
);

-- S03 witnesses the security chain of S02 (ADR-032) and copies the security facts of players.
CREATE TABLE identity_witness (
    id             smallint PRIMARY KEY CHECK (id = 1),
    epoch          bigint   NOT NULL DEFAULT 0,
    number         bigint   NOT NULL DEFAULT 0,
    digest         text     NOT NULL DEFAULT '',
    strikes        integer  NOT NULL DEFAULT 0,
    flagged_at     timestamptz,
    facts_epoch    bigint   NOT NULL DEFAULT 0,
    facts_position bigint   NOT NULL DEFAULT 0,
    copied_at      timestamptz
);
INSERT INTO identity_witness (id) VALUES (1);

CREATE TABLE witness_clearing (
    statement_id uuid        PRIMARY KEY,
    epoch        bigint      NOT NULL,
    number       bigint      NOT NULL,
    digest       text        NOT NULL,
    cleared_at   timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE player_security_copy (
    epoch       bigint      NOT NULL,
    position    bigint      NOT NULL,
    subject_id  uuid        NOT NULL,
    type        text        NOT NULL,
    occurred_at timestamptz NOT NULL,
    PRIMARY KEY (epoch, position)
);
CREATE INDEX player_security_copy_by_subject ON player_security_copy (subject_id);

CREATE FUNCTION account_refuse() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% of % is never removed or rewritten', TG_OP, TG_TABLE_NAME;
END $$;

CREATE FUNCTION account_guard_identity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (NEW.id, NEW.tenant_id, NEW.book_id, NEW.realm_id, NEW.subject_id, NEW.number, NEW.opened_epoch, NEW.opened_at)
        IS DISTINCT FROM
        (OLD.id, OLD.tenant_id, OLD.book_id, OLD.realm_id, OLD.subject_id, OLD.number, OLD.opened_epoch,
            OLD.opened_at) THEN
        RAISE EXCEPTION 'the identity of an account never changes';
    END IF;
    IF NEW.version <= OLD.version THEN
        RAISE EXCEPTION 'the version of an account only advances';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER player_account_identity BEFORE UPDATE ON player_account
    FOR EACH ROW EXECUTE FUNCTION account_guard_identity();

-- A restriction is lifted once and otherwise never changes; the protective classes never lift.
CREATE FUNCTION account_guard_restriction() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.lifted_at IS NOT NULL OR OLD.class <> 'COMMERCIAL' OR
        (NEW.id, NEW.tenant_id, NEW.book_id, NEW.account_id, NEW.kind, NEW.class, NEW.operations, NEW.reason_code,
            NEW.placed_by, NEW.placed_at, NEW.case_id) IS DISTINCT FROM
        (OLD.id, OLD.tenant_id, OLD.book_id, OLD.account_id, OLD.kind, OLD.class, OLD.operations, OLD.reason_code,
            OLD.placed_by, OLD.placed_at, OLD.case_id) THEN
        RAISE EXCEPTION 'this restriction stays';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER account_restriction_guard BEFORE UPDATE ON account_restriction
    FOR EACH ROW EXECUTE FUNCTION account_guard_restriction();

CREATE FUNCTION account_guard_epoch() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF current_user = 'player_account_app' AND NEW.epoch IS DISTINCT FROM OLD.epoch THEN
        RAISE EXCEPTION 'the runtime role never changes the security epoch';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER security_epoch_guard BEFORE UPDATE ON security_epoch
    FOR EACH ROW EXECUTE FUNCTION account_guard_epoch();

CREATE FUNCTION account_guard_receipt() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.response IS NOT NULL THEN
        RAISE EXCEPTION 'the receipt of command % never changes', OLD.command_key;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER command_receipt_once BEFORE UPDATE ON command_receipt
    FOR EACH ROW EXECUTE FUNCTION account_guard_receipt();

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['security_epoch', 'account_head', 'subject_guard', 'book_number', 'player_account',
        'status_change', 'terms_acceptance', 'account_restriction', 'closure_request', 'protective_case',
        'protective_request', 'case_account', 'profile', 'contact_reference', 'external_reference', 'preference',
        'private_read', 'agent_assignment', 'change_request', 'change_decision', 'recovery_release', 'audit_record',
        'command_receipt', 'outbox_event', 'identity_witness', 'witness_clearing', 'player_security_copy']
    LOOP
        EXECUTE format('CREATE TRIGGER %I BEFORE DELETE ON %I FOR EACH ROW EXECUTE FUNCTION account_refuse()',
            t || '_keep', t);
        EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON %I FOR EACH STATEMENT EXECUTE FUNCTION account_refuse()',
            t || '_no_truncate', t);
    END LOOP;
    FOREACH t IN ARRAY ARRAY['status_change', 'terms_acceptance', 'protective_case', 'private_read',
        'change_decision', 'recovery_release', 'audit_record', 'outbox_event', 'witness_clearing',
        'player_security_copy']
    LOOP
        EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE ON %I FOR EACH ROW EXECUTE FUNCTION account_refuse()',
            t || '_frozen', t);
    END LOOP;

    -- ADR-008: row-level security on the tenant-owned tables, as a second layer only.
    FOREACH t IN ARRAY ARRAY['subject_guard', 'book_number', 'player_account', 'status_change', 'terms_acceptance',
        'account_restriction', 'closure_request', 'protective_case', 'protective_request', 'case_account', 'profile',
        'contact_reference', 'external_reference', 'preference', 'private_read', 'agent_assignment',
        'change_request', 'change_decision', 'recovery_release', 'audit_record', 'command_receipt', 'outbox_event']
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format($p$CREATE POLICY tenant_scope ON %I TO player_account_app
            USING (current_setting('ebenyra.tenant', true) = 'platform'
                OR tenant_id::text = current_setting('ebenyra.tenant', true))
            WITH CHECK (current_setting('ebenyra.tenant', true) = 'platform'
                OR tenant_id::text = current_setting('ebenyra.tenant', true))$p$, t);
        EXECUTE format(
            'CREATE POLICY full_read ON %I FOR SELECT TO player_account_backup, player_account_ro USING (true)', t);
    END LOOP;
END $$;

GRANT SELECT ON security_epoch TO player_account_app;
-- SELECT ... FOR SHARE needs an update privilege; the trigger refuses a change of the epoch.
GRANT UPDATE (id) ON security_epoch TO player_account_app;
GRANT SELECT ON account_head TO player_account_app;
GRANT UPDATE (opened_epoch, fact_position) ON account_head TO player_account_app;
GRANT SELECT, INSERT ON subject_guard, book_number, player_account, status_change, terms_acceptance,
    account_restriction, closure_request, protective_case, protective_request, case_account, profile,
    contact_reference, external_reference, preference, private_read, agent_assignment, change_request,
    change_decision, recovery_release, audit_record, command_receipt, outbox_event, witness_clearing,
    player_security_copy TO player_account_app;
GRANT SELECT ON identity_witness TO player_account_app;
GRANT UPDATE (epoch, number, digest, strikes, flagged_at, facts_epoch, facts_position, copied_at)
    ON identity_witness TO player_account_app;
-- SELECT ... FOR UPDATE of the guard row needs an update privilege on one column.
GRANT UPDATE (subject_id) ON subject_guard TO player_account_app;
GRANT UPDATE (next_n) ON book_number TO player_account_app;
GRANT UPDATE (state, version, closed_by, closed_reason, closed_at) ON player_account TO player_account_app;
GRANT UPDATE (lifted_at, lift_requester, lift_approver) ON account_restriction TO player_account_app;
GRANT UPDATE (case_id) ON protective_request TO player_account_app;
GRANT UPDATE (state, failure, updated_at) ON case_account TO player_account_app;
GRANT UPDATE (key_version, sealed, updated_at) ON profile, contact_reference, external_reference
    TO player_account_app;
GRANT UPDATE (value, updated_at) ON preference TO player_account_app;
GRANT UPDATE (valid_to) ON agent_assignment TO player_account_app;
GRANT UPDATE (state) ON change_request TO player_account_app;
GRANT UPDATE (response) ON command_receipt TO player_account_app;

GRANT SELECT ON ALL TABLES IN SCHEMA public TO player_account_backup, player_account_ro;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO player_account_backup;

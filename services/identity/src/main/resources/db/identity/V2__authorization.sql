-- S02 authorization (Spec 012, C3): the permission catalog, roles, grants, restrictions, tenant-scoped references and
-- the record of decisions. Row-level security (ADR-008) is not applied yet: evaluation, standing authority and the
-- containment of a subject read its authority across tenants. Every query carries subject or tenant; this is recorded
-- as an open item of the C3 evidence.

-- The names that services define (ADR-018), with their attributes. A name that is not here cannot be granted. Changed
-- by a migration only. Permissions of the financial and recovery services are deliberately absent.
CREATE TABLE permission (
    name        text    PRIMARY KEY CHECK (name ~ '^[a-z][a-z-]*:[A-Za-z][A-Za-z.:_-]{1,63}$'),
    audiences   text    NOT NULL,
    scope_kinds text    NOT NULL,
    risk        text    NOT NULL CHECK (risk IN ('READ', 'NORMAL', 'SENSITIVE', 'CRITICAL')),
    -- Usable states of the book, or of the tenant for a permission of tenant scope.
    states      text    NOT NULL,
    two_person  boolean NOT NULL
);

INSERT INTO permission VALUES
    ('experience:read', 'PLAYER', 'BOOK', 'READ', 'ACTIVE,SUSPENDED', false),
    ('account:self.read', 'PLAYER', 'BOOK', 'READ', 'ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('account:self.join', 'PLAYER', 'BOOK', 'NORMAL', 'ACTIVE', false),
    ('account:self.update', 'PLAYER', 'BOOK', 'NORMAL', 'ACTIVE,SUSPENDED', false),
    ('account:self.protect', 'PLAYER', 'BOOK', 'NORMAL', 'ACTIVE,SUSPENDED,CLOSING', false),
    ('account:self.close', 'PLAYER', 'BOOK', 'NORMAL', 'ACTIVE,SUSPENDED,CLOSING', false),
    ('identity:self', 'PLAYER', 'BOOK', 'NORMAL', 'ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('trading:read', 'STAFF', 'BOOK', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('trading:ticker', 'STAFF', 'BOOK', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('board:read', 'STAFF', 'BOOK', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('trading:instruct', 'STAFF', 'BOOK', 'NORMAL', 'ACTIVE', false),
    ('trading:publish', 'STAFF', 'BOOK', 'NORMAL', 'ACTIVE', false),
    ('trading:protect', 'STAFF', 'BOOK', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING', false),
    ('trading:configure', 'STAFF', 'BOOK', 'NORMAL', 'DRAFT,ACTIVE', false),
    ('board:write', 'STAFF', 'BOOK', 'NORMAL', 'ACTIVE', false),
    ('board:withdraw', 'STAFF', 'BOOK', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING', false),
    ('publications:write', 'STAFF,WORKLOAD', 'BOOK', 'NORMAL', 'ACTIVE', false),
    ('catalog:read', 'STAFF,WORKLOAD', 'BOOK', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('events:read', 'STAFF,WORKLOAD', 'BOOK', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('markets:read', 'STAFF,WORKLOAD', 'BOOK', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('prices:read', 'STAFF,WORKLOAD', 'BOOK', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('models:read', 'STAFF,WORKLOAD', 'BOOK', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('feed:read', 'STAFF,WORKLOAD', 'BOOK', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('catalog:write', 'STAFF', 'TENANT', 'SENSITIVE', 'ACTIVE', false),
    ('events:write', 'STAFF', 'TENANT', 'NORMAL', 'ACTIVE,SUSPENDED', false),
    ('markets:write', 'STAFF', 'TENANT', 'NORMAL', 'ACTIVE,SUSPENDED', false),
    ('prices:policy', 'STAFF,WORKLOAD', 'BOOK', 'SENSITIVE', 'DRAFT,ACTIVE', false),
    ('prices:calculate', 'STAFF,WORKLOAD', 'BOOK', 'NORMAL', 'DRAFT,ACTIVE', false),
    ('models:write', 'STAFF', 'BOOK', 'SENSITIVE', 'DRAFT,ACTIVE', true),
    ('models:approve', 'STAFF', 'BOOK', 'CRITICAL', 'DRAFT,ACTIVE', true),
    ('models:cover', 'STAFF', 'BOOK', 'NORMAL', 'DRAFT,ACTIVE', false),
    ('feed:map', 'STAFF', 'BOOK', 'SENSITIVE', 'DRAFT,ACTIVE', false),
    ('odds:push', 'INTEGRATION', 'BOOK', 'NORMAL', 'ACTIVE', false),
    ('experience:rebuild', 'WORKLOAD', 'BOOK', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('stream:read', 'WORKLOAD', 'BOOK', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('ticker:read', 'WORKLOAD', 'BOOK', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('main-lines:write', 'WORKLOAD', 'BOOK', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('invalidations:write', 'WORKLOAD', 'BOOK', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('markets:create', 'WORKLOAD', 'BOOK', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('identity:staff.read', 'STAFF', 'TENANT', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('identity:audit.read', 'STAFF', 'TENANT', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('identity:staff.invite', 'STAFF', 'PLATFORM,TENANT,BOOK', 'SENSITIVE', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('identity:grant.write', 'STAFF', 'PLATFORM,TENANT,BOOK', 'SENSITIVE', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('identity:grant.revoke', 'STAFF', 'PLATFORM,TENANT,BOOK', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('identity:grant.confirm', 'STAFF', 'PLATFORM,TENANT,BOOK', 'SENSITIVE', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('identity:restriction.write', 'STAFF', 'TENANT,BOOK', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('identity:restriction.desk', 'STAFF', 'TENANT', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('identity:restriction.lift', 'STAFF', 'TENANT,BOOK', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('identity:player.lock', 'STAFF', 'TENANT,BOOK', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('identity:player.sessions.end', 'STAFF', 'TENANT,BOOK', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('identity:player.disable', 'STAFF', 'TENANT', 'SENSITIVE', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('identity:player.unlock', 'STAFF', 'TENANT', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('identity:player.enable', 'STAFF', 'TENANT', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('identity:player.factor.reset', 'STAFF', 'TENANT', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('identity:staff-subject.lock', 'STAFF', 'PLATFORM', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('identity:staff-subject.sessions.end', 'STAFF', 'PLATFORM', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('identity:staff-subject.disable', 'STAFF', 'PLATFORM', 'SENSITIVE', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('identity:staff-subject.unlock', 'STAFF', 'PLATFORM', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('identity:staff-subject.enable', 'STAFF', 'PLATFORM', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('identity:staff-subject.factor.reset', 'STAFF', 'PLATFORM', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('identity:role.write', 'STAFF', 'TENANT', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('identity:role.withdraw', 'STAFF', 'TENANT', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('identity:integration.write', 'STAFF', 'TENANT', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('identity:integration.revoke', 'STAFF', 'TENANT', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('identity:change.approve', 'STAFF', 'PLATFORM,TENANT,BOOK', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('identity:recovery.attest', 'STAFF', 'PLATFORM,TENANT', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('identity:actor.resolve', 'STAFF', 'PLATFORM', 'SENSITIVE', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('tenancy:tenant.write', 'STAFF', 'PLATFORM', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('tenancy:org.write', 'STAFF', 'TENANT,BOOK', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('tenancy:book.configure', 'STAFF', 'BOOK', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('tenancy:book.rollout', 'STAFF', 'BOOK', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('tenancy:book.activate', 'STAFF', 'BOOK', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('tenancy:book.suspend', 'STAFF', 'BOOK', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('tenancy:domain.write', 'STAFF', 'TENANT', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('tenancy:policy.write', 'STAFF', 'PLATFORM,TENANT,BOOK', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('tenancy:change.approve', 'STAFF', 'PLATFORM,TENANT,BOOK', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('tenancy:policy.read', 'STAFF', 'TENANT,BOOK', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('tenancy:directory.read', 'WORKLOAD', 'PLATFORM', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('tenancy:fence.read', 'WORKLOAD', 'PLATFORM', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('tenancy:subject-security.read', 'WORKLOAD', 'PLATFORM', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('players:read', 'STAFF', 'TENANT,BOOK', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('players:cross-book.read', 'STAFF', 'TENANT', 'READ', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('players:reveal', 'STAFF', 'BOOK', 'SENSITIVE', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('players:profile.write', 'STAFF', 'BOOK', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('players:restrict', 'STAFF', 'TENANT,BOOK', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('players:case.open', 'STAFF', 'TENANT', 'NORMAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', false),
    ('players:release', 'STAFF', 'BOOK', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('players:close', 'STAFF', 'BOOK', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true),
    ('players:agent.assign', 'STAFF', 'BOOK', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true);

-- A role belongs to a tenant, or to the platform (tenant_id NULL). Versions are immutable; one can be withdrawn.
CREATE TABLE access_role (
    id          uuid    PRIMARY KEY,
    tenant_id   uuid,
    name        text    NOT NULL CHECK (length(name) BETWEEN 1 AND 100),
    -- An Auditor role: its holder writes nothing in the tenant.
    independent boolean NOT NULL DEFAULT false
);

CREATE TABLE role_version (
    role_id      uuid        NOT NULL REFERENCES access_role (id),
    version      integer     NOT NULL CHECK (version >= 1),
    created_at   timestamptz NOT NULL,
    withdrawn_at timestamptz,
    PRIMARY KEY (role_id, version)
);

CREATE TABLE role_permission (
    role_id    uuid    NOT NULL,
    version    integer NOT NULL,
    permission text    NOT NULL REFERENCES permission (name),
    usable     boolean NOT NULL,
    delegable  boolean NOT NULL,
    PRIMARY KEY (role_id, version, permission),
    FOREIGN KEY (role_id, version) REFERENCES role_version (role_id, version),
    CHECK (usable OR delegable)
);

-- The head of the authority of a tenant, and one for the platform (the nil identifier). Every change of a grant or
-- restriction locks it and raises the version. Lock order: this row, then subject, then session.
CREATE TABLE tenant_access (
    tenant_id uuid   PRIMARY KEY,
    version   bigint NOT NULL CHECK (version >= 1)
);
INSERT INTO tenant_access VALUES ('00000000-0000-0000-0000-000000000000', 1);

CREATE TABLE access_grant (
    id             uuid        PRIMARY KEY,
    subject_id     uuid        NOT NULL REFERENCES subject (id),
    tenant_id      uuid        REFERENCES tenant_access (tenant_id),
    role_id        uuid        NOT NULL,
    role_version   integer     NOT NULL,
    scope_kind     text        NOT NULL
        CHECK (scope_kind IN ('PLATFORM', 'TENANT', 'ALL_BOOKS', 'OPERATOR_BOOKS', 'BOOK')),
    book_id        uuid,
    operator_id    uuid,
    created_at     timestamptz NOT NULL,
    expires_at     timestamptz,
    -- False after a factor reset until the tenant confirms the grant again.
    confirmed      boolean     NOT NULL,
    -- The security epoch in which the grant was made or attested again.
    attested_epoch bigint      NOT NULL CHECK (attested_epoch >= 1),
    revoked_at     timestamptz,
    FOREIGN KEY (role_id, role_version) REFERENCES role_version (role_id, version),
    CHECK ((scope_kind = 'PLATFORM') = (tenant_id IS NULL)),
    CHECK ((scope_kind = 'BOOK') = (book_id IS NOT NULL)),
    CHECK ((scope_kind = 'OPERATOR_BOOKS') = (operator_id IS NOT NULL))
);
CREATE INDEX access_grant_by_subject ON access_grant (subject_id) WHERE revoked_at IS NULL;

-- Wins over every grant. It names a person and one book or the tenant, never an operator.
CREATE TABLE restriction (
    id         uuid        PRIMARY KEY,
    subject_id uuid        NOT NULL REFERENCES subject (id),
    tenant_id  uuid        NOT NULL REFERENCES tenant_access (tenant_id),
    kind       text        NOT NULL CHECK (kind IN ('TENANT', 'BOOK', 'DESK')),
    book_id    uuid,
    created_at timestamptz NOT NULL,
    lifted_at  timestamptz,
    CHECK ((kind = 'BOOK') = (book_id IS NOT NULL))
);
CREATE INDEX restriction_by_subject ON restriction (subject_id) WHERE lifted_at IS NULL;

-- F012-08: random, stable and never reissued. The global identifiers leave S02 in platform scope only.
CREATE TABLE actor_ref (
    tenant_id  uuid NOT NULL,
    subject_id uuid NOT NULL REFERENCES subject (id),
    actor_ref  uuid NOT NULL UNIQUE,
    PRIMARY KEY (tenant_id, subject_id)
);
CREATE TABLE session_ref (
    tenant_id   uuid NOT NULL,
    session_id  uuid NOT NULL,
    session_ref uuid NOT NULL UNIQUE,
    PRIMARY KEY (tenant_id, session_id)
);

-- Every permitted change, every refusal of a known subject, and a sample of the permitted reads.
CREATE TABLE decision (
    id            uuid        PRIMARY KEY,
    at            timestamptz NOT NULL,
    kind          text        NOT NULL CHECK (kind IN ('EVALUATION', 'STANDING')),
    presenter     text        NOT NULL,
    target        text,
    subject_id    uuid,
    session_id    uuid,
    scope_kind    text,
    tenant_id     uuid,
    book_id       uuid,
    access_class  text,
    permissions   text        NOT NULL,
    outcome       text        NOT NULL CHECK (outcome IN ('PERMITTED', 'REFUSED', 'UNKNOWN')),
    reason        text,
    grant_version bigint,
    epoch         bigint,
    context_id    uuid,
    operation     text,
    operation_key text,
    request_hash  text,
    correlation   text
);
CREATE INDEX decision_by_subject ON decision (subject_id, at);

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['permission', 'access_role', 'role_version', 'role_permission', 'tenant_access',
        'access_grant', 'restriction', 'actor_ref', 'session_ref', 'decision']
    LOOP
        EXECUTE format('CREATE TRIGGER %I BEFORE DELETE ON %I FOR EACH ROW EXECUTE FUNCTION identity_refuse()',
            t || '_keep', t);
        EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON %I FOR EACH STATEMENT EXECUTE FUNCTION identity_refuse()',
            t || '_no_truncate', t);
    END LOOP;
    FOREACH t IN ARRAY ARRAY['permission', 'access_role', 'role_permission', 'actor_ref', 'session_ref', 'decision']
    LOOP
        EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE ON %I FOR EACH ROW EXECUTE FUNCTION identity_refuse()',
            t || '_frozen', t);
    END LOOP;
END $$;

-- What was revoked, lifted or withdrawn never counts again.
CREATE FUNCTION identity_guard_ended() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    ended timestamptz := (to_jsonb(OLD) ->> TG_ARGV[0])::timestamptz;
BEGIN
    IF ended IS NOT NULL THEN
        RAISE EXCEPTION 'an ended row of % never changes', TG_TABLE_NAME;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER access_grant_guard BEFORE UPDATE ON access_grant
    FOR EACH ROW EXECUTE FUNCTION identity_guard_ended('revoked_at');
CREATE TRIGGER restriction_guard BEFORE UPDATE ON restriction
    FOR EACH ROW EXECUTE FUNCTION identity_guard_ended('lifted_at');
CREATE TRIGGER role_version_guard BEFORE UPDATE ON role_version
    FOR EACH ROW EXECUTE FUNCTION identity_guard_ended('withdrawn_at');

GRANT SELECT ON permission TO identity_app;
GRANT SELECT, INSERT ON access_role, role_version, role_permission, tenant_access, access_grant, restriction,
    actor_ref, session_ref, decision TO identity_app;
GRANT UPDATE (withdrawn_at) ON role_version TO identity_app;
GRANT UPDATE (version) ON tenant_access TO identity_app;
GRANT UPDATE (confirmed, attested_epoch, revoked_at) ON access_grant TO identity_app;
GRANT UPDATE (lifted_at) ON restriction TO identity_app;

GRANT SELECT ON permission, access_role, role_version, role_permission, tenant_access, access_grant, restriction,
    actor_ref, session_ref, decision TO identity_backup, identity_ro;

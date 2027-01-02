-- S02 administration (Spec 012, C3 slice b): role templates, grants with two people, staff containment, the tenant
-- recovery key and the security chain. V1 and V2 are frozen.

INSERT INTO permission VALUES
    ('identity:tenant-admin.appoint', 'STAFF', 'TENANT', 'CRITICAL', 'DRAFT,ACTIVE,SUSPENDED,CLOSING,CLOSED', true);

-- A system role is a template of the design: seeded here, grantable in its scopes, copied by a tenant to narrow it.
-- It is the one exception to "the role of a grant belongs to the tenant of the grant".
ALTER TABLE access_role ADD COLUMN system boolean NOT NULL DEFAULT false;
ALTER TABLE access_role ADD COLUMN grant_scopes text NOT NULL DEFAULT 'TENANT,ALL_BOOKS,OPERATOR_BOOKS,BOOK';
ALTER TABLE access_role ADD CONSTRAINT system_role_of_no_tenant CHECK (NOT system OR tenant_id IS NULL);
-- A published version takes no further permission, and only a published one is granted.
ALTER TABLE role_version ADD COLUMN published_at timestamptz;

INSERT INTO access_role (id, tenant_id, name, independent, system, grant_scopes)
SELECT ('00000000-0000-4000-8000-00000000' || code)::uuid, NULL, name, independent, true, scopes
FROM (VALUES
    ('a001', 'Platform Administrator', false, 'PLATFORM'),
    ('a002', 'Platform Auditor', true, 'PLATFORM'),
    ('a010', 'Tenant Administrator', false, 'TENANT'),
    ('a011', 'Operator Administrator', false, 'OPERATOR_BOOKS'),
    ('a012', 'Book Administrator', false, 'BOOK'),
    ('a013', 'Shift Lead', false, 'BOOK,ALL_BOOKS'),
    ('a014', 'Trader', false, 'BOOK,ALL_BOOKS'),
    ('a015', 'Event Desk', false, 'TENANT'),
    ('a016', 'Pricing and Models', false, 'BOOK,ALL_BOOKS'),
    ('a017', 'Model Approver', false, 'BOOK,ALL_BOOKS'),
    ('a018', 'Feed Operator', false, 'BOOK,ALL_BOOKS'),
    ('a019', 'Catalogue Editor', false, 'TENANT'),
    ('a01a', 'Risk Manager', false, 'BOOK,ALL_BOOKS'),
    ('a01b', 'Compliance Officer', false, 'BOOK,TENANT'),
    ('a01c', 'Responsible Gaming Officer', false, 'BOOK,TENANT'),
    ('a01d', 'Cashier Operator', false, 'BOOK'),
    ('a01e', 'Customer Support', false, 'BOOK'),
    ('a01f', 'Support Supervisor', false, 'TENANT'),
    ('a020', 'Auditor', true, 'BOOK,TENANT'),
    -- Given by the recovery command only; it holds nothing but the appointment of Tenant Administrators.
    ('a0f0', 'Recovery Administrator', false, 'TENANT')
) AS t (code, name, independent, scopes);

INSERT INTO role_version (role_id, version, created_at)
SELECT id, 1, now() FROM access_role WHERE system;

-- What a template uses.
INSERT INTO role_permission (role_id, version, permission, usable, delegable)
SELECT ('00000000-0000-4000-8000-00000000' || t.code)::uuid, 1, p, true, false
FROM (VALUES
    ('a001', 'tenancy:tenant.write identity:staff-subject.lock identity:staff-subject.disable identity:staff-subject.sessions.end identity:staff-subject.unlock identity:staff-subject.enable identity:staff-subject.factor.reset identity:recovery.attest identity:change.approve identity:grant.write identity:grant.revoke identity:grant.confirm identity:staff.invite identity:actor.resolve'),
    ('a014', 'trading:instruct trading:publish trading:protect trading:configure trading:read trading:ticker board:read board:write board:withdraw publications:write models:cover catalog:read events:read markets:read prices:read'),
    ('a013', 'trading:instruct trading:publish trading:protect trading:configure trading:read trading:ticker board:read board:write board:withdraw publications:write models:cover catalog:read events:read markets:read prices:read identity:restriction.write tenancy:book.suspend'),
    ('a015', 'events:write markets:write events:read markets:read catalog:read'),
    ('a016', 'prices:policy models:cover models:write models:read prices:read events:read markets:read catalog:read'),
    ('a017', 'models:approve models:read prices:read events:read markets:read catalog:read'),
    ('a018', 'feed:map feed:read events:read markets:read catalog:read'),
    ('a019', 'catalog:write catalog:read'),
    ('a01a', 'trading:protect board:withdraw trading:read trading:ticker board:read prices:read events:read markets:read'),
    ('a01b', 'players:read players:reveal players:restrict players:close players:cross-book.read players:case.open tenancy:policy.write tenancy:policy.read identity:audit.read'),
    ('a01c', 'players:read players:reveal players:restrict players:close players:cross-book.read players:case.open identity:audit.read'),
    ('a01d', 'players:read'),
    ('a01e', 'players:read players:reveal players:profile.write players:restrict identity:player.lock identity:player.sessions.end'),
    ('a01f', 'players:read players:reveal players:profile.write players:restrict identity:player.lock identity:player.sessions.end identity:player.unlock identity:player.enable identity:player.factor.reset identity:player.disable'),
    ('a0f0', 'identity:tenant-admin.appoint')
) AS t (code, names)
CROSS JOIN LATERAL unnest(string_to_array(t.names, ' ')) AS p;

INSERT INTO role_permission (role_id, version, permission, usable, delegable)
SELECT '00000000-0000-4000-8000-00000000a002', 1, name, true, false
FROM permission WHERE name IN ('identity:staff.read', 'identity:audit.read');

INSERT INTO role_permission (role_id, version, permission, usable, delegable)
SELECT '00000000-0000-4000-8000-00000000a020', 1, name, true, false
FROM permission WHERE risk = 'READ' AND audiences LIKE '%STAFF%' AND name NOT LIKE 'players:%';

-- The Tenant Administrator uses tenancy, identity of the tenant, takedown and reads, and gives every staff permission.
INSERT INTO role_permission (role_id, version, permission, usable, delegable)
SELECT '00000000-0000-4000-8000-00000000a010', 1, name,
    (name LIKE 'tenancy:%' AND name <> 'tenancy:tenant.write')
        OR (name LIKE 'identity:%' AND scope_kinds LIKE '%TENANT%')
        OR name = 'board:withdraw' OR risk = 'READ',
    true
FROM permission
WHERE audiences LIKE '%STAFF%' AND (scope_kinds LIKE '%TENANT%' OR scope_kinds LIKE '%BOOK%')
    AND name <> 'identity:tenant-admin.appoint';

INSERT INTO role_permission (role_id, version, permission, usable, delegable)
SELECT role, 1, name,
    risk = 'READ' OR name IN ('tenancy:book.suspend', 'board:withdraw', 'identity:staff.invite', 'identity:grant.write',
        'identity:grant.revoke', 'identity:grant.confirm', 'identity:restriction.write', 'identity:restriction.lift',
        'identity:change.approve', 'players:restrict', 'players:release', 'players:close', 'players:agent.assign'),
    true
FROM permission, (VALUES ('00000000-0000-4000-8000-00000000a011'::uuid),
    ('00000000-0000-4000-8000-00000000a012'::uuid)) AS t (role)
WHERE audiences LIKE '%STAFF%' AND scope_kinds LIKE '%BOOK%';

-- The platform gives platform roles.
ALTER TABLE role_permission DISABLE TRIGGER role_permission_frozen;
UPDATE role_permission SET delegable = true WHERE role_id = '00000000-0000-4000-8000-00000000a001';
ALTER TABLE role_permission ENABLE TRIGGER role_permission_frozen;

-- Every version that exists is published with what it holds.
ALTER TABLE role_version DISABLE TRIGGER role_version_guard;
UPDATE role_version SET published_at = created_at;
ALTER TABLE role_version ENABLE TRIGGER role_version_guard;

CREATE FUNCTION identity_guard_published() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.published_at IS NOT NULL AND NEW.published_at IS DISTINCT FROM OLD.published_at THEN
        RAISE EXCEPTION 'a published version stays published';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER role_version_published BEFORE UPDATE ON role_version
    FOR EACH ROW EXECUTE FUNCTION identity_guard_published();
GRANT UPDATE (published_at) ON role_version TO identity_app;

CREATE FUNCTION identity_guard_sealed() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    published timestamptz;
BEGIN
    SELECT v.published_at INTO published FROM role_version v
        WHERE v.role_id = NEW.role_id AND v.version = NEW.version FOR UPDATE;
    IF published IS NOT NULL THEN
        RAISE EXCEPTION 'a published version takes no further permission';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER role_permission_sealed BEFORE INSERT ON role_permission
    FOR EACH ROW EXECUTE FUNCTION identity_guard_sealed();

-- The role of a grant belongs to the tenant of the grant (NULL: the platform), or is a template of the design used in
-- one of its scopes.
CREATE FUNCTION identity_guard_grant_role() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    found record;
BEGIN
    SELECT r.tenant_id, r.system, r.grant_scopes, v.published_at INTO found
        FROM access_role r JOIN role_version v ON v.role_id = r.id
        WHERE r.id = NEW.role_id AND v.version = NEW.role_version;
    IF found.published_at IS NULL THEN
        RAISE EXCEPTION 'only a published version is granted';
    END IF;
    IF found.system THEN
        IF NOT NEW.scope_kind = ANY (string_to_array(found.grant_scopes, ',')) THEN
            RAISE EXCEPTION 'the template is not granted in this scope';
        END IF;
    ELSIF found.tenant_id IS DISTINCT FROM NEW.tenant_id THEN
        RAISE EXCEPTION 'the role belongs to another tenant than the grant';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER access_grant_role BEFORE INSERT ON access_grant
    FOR EACH ROW EXECUTE FUNCTION identity_guard_grant_role();

ALTER TABLE access_grant ADD COLUMN requested_by uuid REFERENCES subject (id);
ALTER TABLE access_grant ADD COLUMN approved_by uuid REFERENCES subject (id);
ALTER TABLE access_grant ADD CONSTRAINT grant_two_people CHECK (
    approved_by IS NULL OR approved_by IS DISTINCT FROM requested_by);
ALTER TABLE access_grant ADD CONSTRAINT grant_not_self CHECK (
    approved_by IS NULL OR subject_id IS DISTINCT FROM approved_by);

-- The administration mark (D012-14): set once, never cleared.
ALTER TABLE tenant_access ADD COLUMN marked_at timestamptz;
CREATE FUNCTION identity_guard_mark() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.marked_at IS NOT NULL AND NEW.marked_at IS DISTINCT FROM OLD.marked_at THEN
        RAISE EXCEPTION 'the administration mark is never cleared';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER tenant_access_mark BEFORE UPDATE ON tenant_access
    FOR EACH ROW EXECUTE FUNCTION identity_guard_mark();
GRANT UPDATE (marked_at) ON tenant_access TO identity_app;

ALTER TABLE restriction ADD COLUMN placed_by uuid REFERENCES subject (id);

-- approver_id: the second person of an invitation that needs two. reset_subject: the enrolment after a factor reset,
-- whose token is handed over outside the mailbox.
ALTER TABLE invitation ADD COLUMN approver_id uuid REFERENCES subject (id);
ALTER TABLE invitation ADD COLUMN reset_subject uuid REFERENCES subject (id);
ALTER TABLE invitation ADD CONSTRAINT invitation_two_people CHECK (
    approver_id IS NULL OR approver_id IS DISTINCT FROM inviter_id);

-- The bootstrap invitations of C2 name the template, and who accepted one holds it.
UPDATE invitation SET grants = '00000000-0000-4000-8000-00000000a001|PLATFORM||' WHERE bootstrap;
INSERT INTO access_grant (id, subject_id, tenant_id, role_id, role_version, scope_kind, created_at, confirmed,
    attested_epoch)
SELECT gen_random_uuid(), i.subject_id, NULL, '00000000-0000-4000-8000-00000000a001', 1, 'PLATFORM', now(), true,
    i.epoch
FROM invitation i WHERE i.bootstrap AND i.accepted_at IS NOT NULL
    AND i.epoch = (SELECT epoch FROM security_epoch);

-- A change that waits for its second person.
CREATE TABLE access_change (
    id         uuid        PRIMARY KEY,
    kind       text        NOT NULL,
    tenant_id  uuid,
    requester  uuid        NOT NULL REFERENCES subject (id),
    payload    text        NOT NULL,
    state      text        NOT NULL CHECK (state IN ('PENDING', 'APPLIED', 'REJECTED')),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    epoch      bigint      NOT NULL,
    decided_by uuid        REFERENCES subject (id),
    decided_at timestamptz,
    CHECK (decided_by IS NULL OR decided_by IS DISTINCT FROM requester),
    CHECK ((state = 'PENDING') = (decided_by IS NULL))
);
CREATE INDEX access_change_pending ON access_change (tenant_id) WHERE state = 'PENDING';

-- F012-09: distinct subjects that one person locked or disabled.
CREATE TABLE staff_containment (
    id         uuid        PRIMARY KEY,
    actor_id   uuid        NOT NULL REFERENCES subject (id),
    subject_id uuid        NOT NULL REFERENCES subject (id),
    action     text        NOT NULL CHECK (action IN ('LOCK', 'DISABLE')),
    at         timestamptz NOT NULL
);
CREATE INDEX staff_containment_by_actor ON staff_containment (actor_id, action, at);

-- The public key of the tenant recovery authority. A replacement is a new version; nothing is removed.
CREATE TABLE tenant_recovery_key (
    tenant_id     uuid        NOT NULL REFERENCES tenant_access (tenant_id),
    version       integer     NOT NULL CHECK (version >= 1),
    public_key    text        NOT NULL,
    fingerprint   text        NOT NULL CHECK (fingerprint ~ '^[0-9a-f]{64}$'),
    holder_one    text        NOT NULL,
    holder_two    text        NOT NULL CHECK (holder_two <> holder_one),
    registered_by uuid        NOT NULL REFERENCES subject (id),
    approved_by   uuid        NOT NULL REFERENCES subject (id),
    created_at    timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, version),
    CHECK (approved_by <> registered_by)
);

CREATE TABLE tenant_statement_use (
    statement_id uuid        PRIMARY KEY,
    tenant_id    uuid        NOT NULL,
    purpose      text        NOT NULL,
    used_at      timestamptz NOT NULL
);

-- ADR-032 point 5: every security change is a fact; each fact is chained with the one before.
CREATE TABLE security_chain (
    position bigint PRIMARY KEY CHECK (position >= 1),
    epoch    bigint NOT NULL,
    digest   text   NOT NULL CHECK (digest ~ '^[0-9a-f]{64}$')
);

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['access_change', 'staff_containment', 'tenant_recovery_key', 'tenant_statement_use',
        'security_chain']
    LOOP
        EXECUTE format('CREATE TRIGGER %I BEFORE DELETE ON %I FOR EACH ROW EXECUTE FUNCTION identity_refuse()',
            t || '_keep', t);
        EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON %I FOR EACH STATEMENT EXECUTE FUNCTION identity_refuse()',
            t || '_no_truncate', t);
    END LOOP;
    FOREACH t IN ARRAY ARRAY['staff_containment', 'tenant_recovery_key', 'tenant_statement_use', 'security_chain']
    LOOP
        EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE ON %I FOR EACH ROW EXECUTE FUNCTION identity_refuse()',
            t || '_frozen', t);
    END LOOP;
END $$;

-- A decided change never changes again.
CREATE FUNCTION identity_guard_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.state <> 'PENDING' THEN
        RAISE EXCEPTION 'a decided change never changes';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER access_change_guard BEFORE UPDATE ON access_change
    FOR EACH ROW EXECUTE FUNCTION identity_guard_change();

GRANT SELECT, INSERT ON access_change, staff_containment, tenant_recovery_key, tenant_statement_use, security_chain
    TO identity_app;
GRANT UPDATE (state, decided_by, decided_at) ON access_change TO identity_app;
GRANT SELECT ON access_change, staff_containment, tenant_recovery_key, tenant_statement_use, security_chain
    TO identity_backup, identity_ro;

-- C3 clarification 18: the position and digest of the S01 directory that S02 last read. A first read after a start has
-- to pass through them.
CREATE TABLE directory_witness (
    id       smallint PRIMARY KEY CHECK (id = 1),
    epoch    bigint   NOT NULL,
    position bigint   NOT NULL,
    digest   text     NOT NULL CHECK (digest ~ '^[0-9a-f]{64}$')
);
CREATE TRIGGER directory_witness_keep BEFORE DELETE ON directory_witness
    FOR EACH ROW EXECUTE FUNCTION identity_refuse();
GRANT SELECT, INSERT ON directory_witness TO identity_app;
GRANT UPDATE (epoch, position, digest) ON directory_witness TO identity_app;
GRANT SELECT ON directory_witness TO identity_backup, identity_ro;

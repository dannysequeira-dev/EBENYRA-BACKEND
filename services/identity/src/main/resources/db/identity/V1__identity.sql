-- S02 identity: realms, subjects, local credentials, sessions, attempts, facts and audit.
-- Row-level security (ADR-008) was evaluated and is not used here: every look-up of a session or a one-time token is
-- by a digest before any tenant is known, and the platform staff realm has no tenant. Queries carry realm or subject.

-- Written by the owner role only, by the restore procedure. The runtime role reads and locks it.
CREATE TABLE security_epoch (
    id    smallint PRIMARY KEY CHECK (id = 1),
    epoch bigint   NOT NULL CHECK (epoch >= 1)
);
INSERT INTO security_epoch VALUES (1, 1);

-- The last epoch that was opened, and the head that orders the facts in commit order.
CREATE TABLE identity_head (
    id            smallint PRIMARY KEY CHECK (id = 1),
    opened_epoch  bigint   NOT NULL,
    fact_position bigint   NOT NULL
);
INSERT INTO identity_head VALUES (1, 1, 0);

CREATE TABLE realm (
    id        uuid PRIMARY KEY,
    audience  text NOT NULL CHECK (audience IN ('PLAYER', 'STAFF')),
    tenant_id uuid,
    CHECK ((audience = 'PLAYER') = (tenant_id IS NOT NULL)),
    UNIQUE (id, audience)
);
-- One player realm for each tenant, and one staff realm for the platform.
CREATE UNIQUE INDEX realm_one_player ON realm (tenant_id) WHERE audience = 'PLAYER';
CREATE UNIQUE INDEX realm_one_staff ON realm (audience) WHERE audience = 'STAFF';
INSERT INTO realm VALUES ('00000000-0000-4000-8000-0000000000f0', 'STAFF', NULL);

CREATE TABLE subject (
    id                 uuid        PRIMARY KEY,
    realm_id           uuid        NOT NULL REFERENCES realm (id),
    state              text        NOT NULL
        CHECK (state IN ('PENDING', 'ACTIVE', 'EXPIRED', 'LOCKED', 'DISABLED', 'RECOVERY_HOLD')),
    version            bigint      NOT NULL CHECK (version >= 1),
    credential_version bigint      NOT NULL CHECK (credential_version >= 1),
    created_at         timestamptz NOT NULL,
    pending_expires_at timestamptz,
    UNIQUE (id, realm_id)
);

CREATE TABLE login_name (
    subject_id  uuid        PRIMARY KEY,
    realm_id    uuid        NOT NULL,
    email       text        NOT NULL CHECK (length(email) BETWEEN 3 AND 254),
    verified_at timestamptz,
    -- HINT: the address that a provider stated. It reserves no name, signs nobody in and recovers nothing.
    kind        text        NOT NULL DEFAULT 'LOCAL' CHECK (kind IN ('LOCAL', 'HINT')),
    FOREIGN KEY (subject_id, realm_id) REFERENCES subject (id, realm_id)
);
-- A verified name is unique in a realm; an unverified one reserves nothing against it.
CREATE UNIQUE INDEX login_name_verified ON login_name (realm_id, email) WHERE verified_at IS NOT NULL AND kind = 'LOCAL';
CREATE UNIQUE INDEX login_name_pending ON login_name (realm_id, email) WHERE verified_at IS NULL AND kind = 'LOCAL';

-- The encoded form carries the Argon2id parameters.
CREATE TABLE password_credential (
    subject_id    uuid        PRIMARY KEY REFERENCES subject (id),
    hash          text        NOT NULL CHECK (hash LIKE '$argon2id$%'),
    set_at        timestamptz NOT NULL,
    terms_version text
);

CREATE TABLE one_time_token (
    digest             text        PRIMARY KEY CHECK (digest ~ '^[0-9a-f]{64}$'),
    purpose            text        NOT NULL CHECK (purpose IN ('VERIFY', 'RECOVER', 'FACTOR', 'TERMS', 'CONFIRM')),
    subject_id         uuid        NOT NULL REFERENCES subject (id),
    credential_version bigint      NOT NULL,
    epoch              bigint      NOT NULL,
    expires_at         timestamptz NOT NULL,
    consumed_at        timestamptz,
    -- The host where a second factor or the terms are awaited; empty for staff and for mailed links. For CONFIRM it
    -- holds the session that asked.
    host               text
);
CREATE INDEX one_time_token_by_subject ON one_time_token (subject_id);

CREATE TABLE session (
    id               uuid        PRIMARY KEY,
    handle_digest    text        NOT NULL UNIQUE CHECK (handle_digest ~ '^[0-9a-f]{64}$'),
    subject_id       uuid        NOT NULL,
    realm_id         uuid        NOT NULL,
    host             text,
    domain_id        uuid,
    assurance        text        NOT NULL CHECK (assurance IN ('L1', 'L2', 'L3')),
    authenticated_at timestamptz NOT NULL,
    created_at       timestamptz NOT NULL,
    last_activity_at timestamptz NOT NULL,
    idle_seconds     integer     NOT NULL CHECK (idle_seconds > 0),
    expires_at       timestamptz NOT NULL,
    epoch            bigint      NOT NULL,
    ended_at         timestamptz,
    end_reason       text,
    -- Opens nothing but the enrolment of a second factor and the sign-out.
    restricted       boolean     NOT NULL DEFAULT false,
    CHECK ((host IS NULL) = (domain_id IS NULL)),
    CHECK ((ended_at IS NULL) = (end_reason IS NULL)),
    FOREIGN KEY (subject_id, realm_id) REFERENCES subject (id, realm_id)
);
CREATE INDEX session_live ON session (subject_id, created_at) WHERE ended_at IS NULL;

CREATE TABLE device (
    digest     text        PRIMARY KEY CHECK (digest ~ '^[0-9a-f]{64}$'),
    subject_id uuid        NOT NULL,
    realm_id   uuid        NOT NULL,
    host       text        NOT NULL,
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    FOREIGN KEY (subject_id, realm_id) REFERENCES subject (id, realm_id)
);
CREATE INDEX device_by_subject ON device (subject_id, created_at);

-- Reservations of attempts, committed before any hashing. Keys are keyed digests (HMAC with a runtime secret), never
-- a name or an address.
CREATE TABLE attempt (
    id         uuid        PRIMARY KEY,
    kind       text        NOT NULL CHECK (kind IN ('PASSWORD', 'FACTOR', 'REGISTRATION', 'RECOVERY', 'FEDERATED', 'PASSKEY', 'INVITATION', 'CONTAINMENT', 'SESSION', 'REDEMPTION')),
    realm_key  text        NOT NULL,
    name_key   text        NOT NULL,
    source_key text        NOT NULL,
    net_key    text        NOT NULL,
    device     text,
    at         timestamptz NOT NULL,
    outcome    text        NOT NULL CHECK (outcome IN ('PENDING', 'FAILED', 'SUCCEEDED', 'VOID'))
);
CREATE INDEX attempt_by_name ON attempt (kind, name_key, at);
CREATE INDEX attempt_by_source ON attempt (kind, source_key, at);
CREATE INDEX attempt_by_realm ON attempt (kind, realm_key, at);
CREATE INDEX attempt_by_net ON attempt (kind, net_key, at);

-- A second factor: the secret is sealed with a versioned key that is not in the database.
CREATE TABLE totp_factor (
    subject_id          uuid        PRIMARY KEY REFERENCES subject (id),
    secret              bytea,
    key_version         integer,
    confirmed_at        timestamptz,
    last_step           bigint      NOT NULL DEFAULT 0,
    pending_secret      bytea,
    pending_key_version integer,
    CHECK ((secret IS NULL) = (confirmed_at IS NULL))
);

CREATE TABLE recovery_code (
    subject_id uuid        NOT NULL REFERENCES subject (id),
    digest     text        NOT NULL CHECK (digest ~ '^[0-9a-f]{64}$'),
    used_at    timestamptz,
    PRIMARY KEY (subject_id, digest)
);

-- Linked by issuer and subject of the provider, never by an address.
CREATE TABLE external_identity (
    id               uuid        PRIMARY KEY,
    subject_id       uuid        NOT NULL,
    realm_id         uuid        NOT NULL,
    issuer           text        NOT NULL,
    external_subject text        NOT NULL,
    linked_at        timestamptz NOT NULL,
    terms_version    text,
    UNIQUE (realm_id, issuer, external_subject),
    FOREIGN KEY (subject_id, realm_id) REFERENCES subject (id, realm_id)
);
CREATE INDEX external_identity_by_subject ON external_identity (subject_id);

-- One sign-in or link at the provider, consumed once.
CREATE TABLE federated_flow (
    state_digest   text        PRIMARY KEY CHECK (state_digest ~ '^[0-9a-f]{64}$'),
    browser_digest text        NOT NULL,
    nonce          text        NOT NULL,
    verifier       text        NOT NULL,
    host           text        NOT NULL,
    purpose        text        NOT NULL CHECK (purpose IN ('LOGIN', 'LINK')),
    session_digest text,
    expires_at     timestamptz NOT NULL,
    epoch          bigint      NOT NULL,
    consumed_at    timestamptz,
    CHECK ((purpose = 'LINK') = (session_digest IS NOT NULL))
);

-- Security notices, written with the change that causes them and sent afterwards. No address and no token is stored.
CREATE TABLE notice (
    id         uuid        PRIMARY KEY,
    subject_id uuid        NOT NULL REFERENCES subject (id),
    tenant_id  uuid,
    kind       text        NOT NULL,
    host       text,
    priority   smallint    NOT NULL,
    created_at timestamptz NOT NULL,
    next_at    timestamptz NOT NULL,
    attempts   integer     NOT NULL DEFAULT 0,
    sent_at    timestamptz
);
CREATE INDEX notice_due ON notice (next_at) WHERE sent_at IS NULL;

-- Passkeys of staff: the credential as the verifier needs it, and its use counter.
CREATE TABLE passkey (
    id            uuid        PRIMARY KEY,
    subject_id    uuid        NOT NULL REFERENCES subject (id),
    credential_id bytea       NOT NULL UNIQUE,
    data          bytea       NOT NULL,
    sign_count    bigint      NOT NULL CHECK (sign_count >= 0),
    created_at    timestamptz NOT NULL
);
CREATE INDEX passkey_by_subject ON passkey (subject_id);

-- A challenge is consumed by removing it: one caller only.
CREATE TABLE passkey_challenge (
    digest     text        PRIMARY KEY CHECK (digest ~ '^[0-9a-f]{64}$'),
    purpose    text        NOT NULL CHECK (purpose IN ('REGISTER', 'ASSERT')),
    subject_id uuid        REFERENCES subject (id),
    epoch      bigint      NOT NULL,
    expires_at timestamptz NOT NULL,
    CHECK ((purpose = 'REGISTER') = (subject_id IS NOT NULL))
);

-- Invitations of staff. The grants are pending until the invited person is active with a second factor; C3 gives them.
CREATE TABLE invitation (
    id           uuid        PRIMARY KEY,
    token_digest text        NOT NULL UNIQUE CHECK (token_digest ~ '^[0-9a-f]{64}$'),
    tenant_id    uuid,
    email        text        NOT NULL,
    grants       text        NOT NULL,
    inviter_id   uuid        REFERENCES subject (id),
    bootstrap    boolean     NOT NULL,
    secret       bytea,
    key_version  integer,
    created_at   timestamptz NOT NULL,
    expires_at   timestamptz NOT NULL,
    epoch        bigint      NOT NULL,
    accepted_at  timestamptz,
    voided_at    timestamptz,
    subject_id   uuid        REFERENCES subject (id),
    CHECK (bootstrap = (inviter_id IS NULL)),
    CHECK ((accepted_at IS NULL) = (subject_id IS NULL))
);

-- Each signed statement is used once; the first bootstrap runs once for each epoch.
CREATE TABLE bootstrap_use (
    statement_id uuid        PRIMARY KEY,
    purpose      text        NOT NULL CHECK (purpose IN ('BOOTSTRAP', 'REPLACEMENT')),
    epoch        bigint      NOT NULL,
    used_at      timestamptz NOT NULL
);
CREATE UNIQUE INDEX bootstrap_once ON bootstrap_use (epoch) WHERE purpose = 'BOOTSTRAP';

-- Refusals that write no row of their own are summed by minute, so that a flood exhausts neither memory nor audit.
CREATE TABLE refusal_count (
    minute timestamptz NOT NULL,
    reason text        NOT NULL,
    count  bigint      NOT NULL,
    PRIMARY KEY (minute, reason)
);

CREATE TABLE fact (
    position          bigint      PRIMARY KEY,
    event_id          uuid        NOT NULL UNIQUE,
    event_type        text        NOT NULL,
    aggregate_type    text        NOT NULL,
    aggregate_id      uuid        NOT NULL,
    aggregate_version bigint      NOT NULL,
    tenant_id         uuid,
    actor_kind        text        NOT NULL,
    actor_id          text        NOT NULL,
    presenter         text        NOT NULL,
    payload           text        NOT NULL,
    payload_hash      text        NOT NULL,
    epoch             bigint      NOT NULL,
    occurred_at       timestamptz NOT NULL,
    UNIQUE (aggregate_id, event_type, aggregate_version)
);

CREATE TABLE auth_audit (
    id          uuid        PRIMARY KEY,
    at          timestamptz NOT NULL,
    actor_kind  text        NOT NULL,
    actor_id    text,
    presenter   text        NOT NULL,
    realm_id    uuid,
    tenant_id   uuid,
    target      text,
    operation   text        NOT NULL,
    outcome     text        NOT NULL CHECK (outcome IN ('DONE', 'REFUSED')),
    reason_code text,
    epoch       bigint      NOT NULL,
    correlation text,
    source      text
);

CREATE FUNCTION identity_refuse() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'rows of % are never removed or changed', TG_TABLE_NAME;
END $$;
DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['realm', 'subject', 'fact', 'auth_audit', 'bootstrap_use']
    LOOP
        EXECUTE format('CREATE TRIGGER %I BEFORE DELETE ON %I FOR EACH ROW EXECUTE FUNCTION identity_refuse()',
            t || '_keep', t);
        EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON %I FOR EACH STATEMENT EXECUTE FUNCTION identity_refuse()',
            t || '_no_truncate', t);
    END LOOP;
    FOREACH t IN ARRAY ARRAY['fact', 'auth_audit', 'realm', 'bootstrap_use']
    LOOP
        EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE ON %I FOR EACH ROW EXECUTE FUNCTION identity_refuse()',
            t || '_frozen', t);
    END LOOP;
END $$;

-- Only an ended session is purged; the audit keeps what happened.
CREATE FUNCTION identity_guard_session_removal() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.ended_at IS NULL THEN
        RAISE EXCEPTION 'a live session is never removed';
    END IF;
    RETURN OLD;
END $$;
CREATE TRIGGER session_keep BEFORE DELETE ON session
    FOR EACH ROW EXECUTE FUNCTION identity_guard_session_removal();
CREATE TRIGGER session_no_truncate BEFORE TRUNCATE ON session
    FOR EACH STATEMENT EXECUTE FUNCTION identity_refuse();

-- An ended session never lives again.
CREATE FUNCTION identity_guard_session() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.ended_at IS NOT NULL THEN
        RAISE EXCEPTION 'an ended session never changes';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER session_guard BEFORE UPDATE ON session FOR EACH ROW EXECUTE FUNCTION identity_guard_session();

CREATE FUNCTION identity_guard_epoch() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF current_user = 'identity_app' THEN
        RAISE EXCEPTION 'the runtime role never changes the security epoch';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER security_epoch_guard BEFORE UPDATE ON security_epoch
    FOR EACH ROW EXECUTE FUNCTION identity_guard_epoch();

GRANT SELECT ON security_epoch TO identity_app;
-- A row lock needs the right to update a column; the trigger refuses every change.
GRANT UPDATE (id) ON security_epoch TO identity_app;
GRANT SELECT ON identity_head TO identity_app;
GRANT UPDATE (opened_epoch, fact_position) ON identity_head TO identity_app;
GRANT SELECT, INSERT ON realm, subject, login_name, password_credential, one_time_token, session, device, attempt,
    refusal_count, fact, auth_audit, totp_factor, recovery_code, external_identity, federated_flow, notice,
    passkey, passkey_challenge, invitation, bootstrap_use TO identity_app;
GRANT UPDATE (secret, key_version, confirmed_at, last_step, pending_secret, pending_key_version) ON totp_factor
    TO identity_app;
GRANT UPDATE (used_at) ON recovery_code TO identity_app;
GRANT UPDATE (sign_count) ON passkey TO identity_app;
GRANT UPDATE (secret, key_version, accepted_at, voided_at, subject_id) ON invitation TO identity_app;
GRANT UPDATE (consumed_at) ON federated_flow TO identity_app;
GRANT UPDATE (terms_version) ON external_identity TO identity_app;
GRANT UPDATE (next_at, attempts, sent_at) ON notice TO identity_app;
GRANT UPDATE (assurance, authenticated_at, restricted) ON session TO identity_app;
GRANT UPDATE (state, version, credential_version, pending_expires_at) ON subject TO identity_app;
GRANT UPDATE (verified_at) ON login_name TO identity_app;
GRANT UPDATE (hash, set_at, terms_version) ON password_credential TO identity_app;
GRANT UPDATE (consumed_at) ON one_time_token TO identity_app;
GRANT UPDATE (last_activity_at, ended_at, end_reason, handle_digest) ON session TO identity_app;
GRANT UPDATE (outcome) ON attempt TO identity_app;
GRANT UPDATE (count) ON refusal_count TO identity_app;
GRANT DELETE ON one_time_token, device, attempt, session, login_name, password_credential, totp_factor,
    recovery_code, external_identity, federated_flow, notice, passkey, passkey_challenge, invitation TO identity_app;

GRANT SELECT ON ALL TABLES IN SCHEMA public TO identity_backup, identity_ro;

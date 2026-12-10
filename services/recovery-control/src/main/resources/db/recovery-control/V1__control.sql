-- Recovery control plane (ADR-020): recovery epochs, checkpoint registration, the authority trust
-- registry, approvals and the control log. It lives in its own PostgreSQL cluster and holds no
-- financial data. The triggers bind the runtime role. The owner role runs migrations and could
-- remove them.

CREATE FUNCTION reject_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'append-only: % of % is refused', TG_OP, TG_TABLE_NAME;
END $$;

CREATE TABLE control_log (
    seq          bigint      PRIMARY KEY CHECK (seq >= 1),
    prev_digest  char(64)    NOT NULL,
    entry_digest char(64)    NOT NULL UNIQUE,
    kind         text        NOT NULL,
    body         bytea       NOT NULL,
    actor        text        NOT NULL,
    recorded_at  timestamptz NOT NULL DEFAULT now(),
    -- Proves to the head that its entry belongs to the same transaction.
    created_xact xid8        NOT NULL
);

-- The database numbers and chains every entry, whatever the writer supplies.
CREATE FUNCTION chain_control_log() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    last_seq    bigint;
    last_digest char(64);
BEGIN
    PERFORM pg_advisory_xact_lock(hashtext('ebenyra.control_log'));
    SELECT seq, entry_digest INTO last_seq, last_digest FROM control_log ORDER BY seq DESC LIMIT 1;
    NEW.seq := coalesce(last_seq, 0) + 1;
    NEW.prev_digest := coalesce(last_digest, repeat('0', 64));
    NEW.entry_digest := encode(sha256(convert_to(NEW.prev_digest || NEW.kind, 'UTF8') || NEW.body), 'hex');
    NEW.recorded_at := now();
    NEW.created_xact := pg_current_xact_id();
    RETURN NEW;
END $$;

CREATE TRIGGER control_log_chain BEFORE INSERT ON control_log
    FOR EACH ROW EXECUTE FUNCTION chain_control_log();

CREATE TABLE control_head (
    singleton             boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    environment           text    NOT NULL,
    deployment            text    NOT NULL,
    epoch                 bigint  NOT NULL CHECK (epoch >= 0),
    latest_checkpoint_seq bigint  NOT NULL DEFAULT 0,
    log_seq               bigint  NOT NULL REFERENCES control_log,
    phase                 text    NOT NULL CHECK (phase IN (
        'LEGACY', 'OPEN', 'FENCING', 'FENCED', 'RESTORING', 'REASSERTING', 'RECONCILING',
        'AWAITING_AUTHORIZATION')),
    intake                boolean NOT NULL DEFAULT false,
    incident_id           uuid,
    trust_version         bigint  NOT NULL DEFAULT 0,
    CHECK (NOT intake OR phase = 'OPEN')
);

CREATE FUNCTION guard_head_insert() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.phase <> 'LEGACY' OR NEW.epoch <> 0 OR NEW.intake OR NEW.latest_checkpoint_seq <> 0
            OR NEW.incident_id IS NOT NULL THEN
        RAISE EXCEPTION 'the control head must start at the beginning';
    END IF;
    RETURN NEW;
END $$;

CREATE FUNCTION guard_head_update() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.singleton IS DISTINCT FROM OLD.singleton OR NEW.environment <> OLD.environment
            OR NEW.deployment <> OLD.deployment THEN
        RAISE EXCEPTION 'the control head identity is immutable';
    END IF;
    IF NEW.epoch < OLD.epoch OR NEW.latest_checkpoint_seq < OLD.latest_checkpoint_seq
            OR NEW.log_seq < OLD.log_seq OR NEW.trust_version < OLD.trust_version THEN
        RAISE EXCEPTION 'the control head never decreases';
    END IF;
    -- A new incident may start from any phase, and only that changes the epoch.
    IF NEW.phase = 'FENCING' AND NEW.epoch = OLD.epoch + 1 THEN
        RETURN NEW;
    END IF;
    IF NEW.epoch <> OLD.epoch THEN
        RAISE EXCEPTION 'the epoch advances by one and only when fencing starts';
    END IF;
    IF NEW.phase <> OLD.phase AND (OLD.phase, NEW.phase) NOT IN (
            ('FENCING', 'FENCED'), ('FENCED', 'RESTORING'), ('RESTORING', 'REASSERTING'),
            ('REASSERTING', 'RECONCILING'), ('RECONCILING', 'AWAITING_AUTHORIZATION'),
            ('AWAITING_AUTHORIZATION', 'RECONCILING'), ('AWAITING_AUTHORIZATION', 'OPEN')) THEN
        RAISE EXCEPTION 'the control head cannot move from % to %', OLD.phase, NEW.phase;
    END IF;
    IF NEW.intake AND NOT OLD.intake AND OLD.phase <> 'OPEN' THEN
        RAISE EXCEPTION 'the control head reopens with intake closed';
    END IF;
    IF OLD.intake AND NOT NEW.intake THEN
        RAISE EXCEPTION 'only a new incident closes intake';
    END IF;
    RETURN NEW;
END $$;

CREATE FUNCTION require_head_log_entry() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM control_log WHERE seq = NEW.log_seq AND created_xact = pg_current_xact_id()) THEN
        RAISE EXCEPTION 'the control head needs a log entry of its own transaction';
    END IF;
    RETURN NULL;
END $$;

CREATE TRIGGER control_head_starts BEFORE INSERT ON control_head
    FOR EACH ROW EXECUTE FUNCTION guard_head_insert();
CREATE TRIGGER control_head_moves BEFORE UPDATE ON control_head
    FOR EACH ROW EXECUTE FUNCTION guard_head_update();
CREATE CONSTRAINT TRIGGER control_head_logged AFTER INSERT OR UPDATE ON control_head
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION require_head_log_entry();

-- The root keys are kept so that the signatures can be verified again against the configured
-- fingerprints.
CREATE TABLE trust_document (
    version            bigint   PRIMARY KEY,
    digest             char(64) NOT NULL UNIQUE,
    body               bytea    NOT NULL,
    technical_root_key bytea    NOT NULL,
    financial_root_key bytea    NOT NULL,
    technical_root_sig bytea    NOT NULL,
    financial_root_sig bytea    NOT NULL,
    log_seq            bigint   NOT NULL REFERENCES control_log
);

-- One role per principal, one principal per subject.
CREATE TABLE principal (
    principal_id text PRIMARY KEY,
    subject      text NOT NULL UNIQUE,
    role         text NOT NULL CHECK (role IN ('TECHNICAL', 'FINANCIAL'))
);

CREATE TABLE authority_key (
    key_id        text        NOT NULL,
    key_version   int         NOT NULL,
    principal_id  text        NOT NULL REFERENCES principal,
    public_key    bytea       NOT NULL,
    -- The same key under two identifiers, roles or versions is refused.
    key_digest    char(64)    NOT NULL UNIQUE,
    not_before    timestamptz NOT NULL,
    not_after     timestamptz NOT NULL CHECK (not_after > not_before),
    trust_version bigint      NOT NULL REFERENCES trust_document,
    PRIMARY KEY (key_id, key_version)
);

-- A key identifier never moves to another principal. A unique index cannot say this, because one
-- principal rotates through several versions of one identifier.
CREATE FUNCTION guard_key_owner() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM pg_advisory_xact_lock(hashtext('ebenyra.authority_key'), hashtext(NEW.key_id));
    IF EXISTS (SELECT 1 FROM authority_key WHERE key_id = NEW.key_id AND principal_id <> NEW.principal_id) THEN
        RAISE EXCEPTION 'key % belongs to another principal', NEW.key_id;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER authority_key_owner BEFORE INSERT ON authority_key
    FOR EACH ROW EXECUTE FUNCTION guard_key_owner();

CREATE TABLE key_revocation (
    key_id       text,
    key_version  int,
    reason       text        NOT NULL,
    effective_at timestamptz NOT NULL,
    statement    bytea       NOT NULL,
    signature    bytea       NOT NULL,
    nonce        char(32)    NOT NULL UNIQUE,
    log_seq      bigint      NOT NULL,
    PRIMARY KEY (key_id, key_version),
    FOREIGN KEY (key_id, key_version) REFERENCES authority_key
);

CREATE TABLE backup_registration (
    manifest_digest     char(64) PRIMARY KEY,
    manifest            bytea    NOT NULL,
    state               text     NOT NULL CHECK (state IN ('PENDING', 'REGISTERED', 'REJECTED')),
    verification_digest char(64),
    checkpoint_seq      bigint   UNIQUE,
    registered_by       text     NOT NULL,
    verified_by         text,
    CHECK ((state = 'REGISTERED') = (checkpoint_seq IS NOT NULL AND verification_digest IS NOT NULL)),
    CHECK (verified_by IS NULL OR verified_by <> registered_by)
);

CREATE FUNCTION guard_backup_registration() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.state <> 'PENDING' THEN
            RAISE EXCEPTION 'a registration must start pending';
        END IF;
        RETURN NEW;
    END IF;
    IF NEW.manifest_digest <> OLD.manifest_digest OR NEW.manifest <> OLD.manifest
            OR NEW.registered_by <> OLD.registered_by THEN
        RAISE EXCEPTION 'the registered manifest is immutable';
    END IF;
    IF OLD.state <> 'PENDING' OR NEW.state NOT IN ('REGISTERED', 'REJECTED') THEN
        RAISE EXCEPTION 'a registration cannot move from % to %', OLD.state, NEW.state;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER backup_registration_guard BEFORE INSERT OR UPDATE ON backup_registration
    FOR EACH ROW EXECUTE FUNCTION guard_backup_registration();

CREATE TABLE recovery_incident (
    incident_id            uuid   PRIMARY KEY,
    epoch                  bigint NOT NULL UNIQUE,
    reason                 text   NOT NULL,
    initiated_by           text   NOT NULL,
    restore_checkpoint_seq bigint REFERENCES backup_registration (checkpoint_seq),
    restored_services      text[],
    evidence_digest        char(64),
    reopened_log_seq       bigint
);

CREATE TABLE incident_evidence (
    incident_id uuid     REFERENCES recovery_incident,
    kind        text     NOT NULL CHECK (kind IN ('RUN', 'QUARANTINE', 'REASSERTION', 'ESCALATION')),
    item_key    text     NOT NULL,
    digest      char(64) NOT NULL,
    body        bytea    NOT NULL,
    log_seq     bigint   NOT NULL,
    PRIMARY KEY (incident_id, kind, item_key)
);

CREATE TABLE approval (
    approval_id      uuid        PRIMARY KEY,
    incident_id      uuid        NOT NULL REFERENCES recovery_incident,
    role             text        NOT NULL,
    principal_id     text        NOT NULL,
    key_id           text        NOT NULL,
    key_version      int         NOT NULL,
    nonce            char(32)    NOT NULL UNIQUE,
    statement        bytea       NOT NULL,
    signature        bytea       NOT NULL,
    statement_digest char(64)    NOT NULL,
    evidence_digest  char(64)    NOT NULL,
    expires_at       timestamptz NOT NULL,
    state            text        NOT NULL CHECK (state IN ('PENDING', 'CONSUMED', 'VOID')),
    void_reason      text,
    log_seq          bigint      NOT NULL
);
CREATE UNIQUE INDEX approval_one_pending_per_role ON approval (incident_id, role) WHERE state = 'PENDING';

CREATE FUNCTION guard_approval() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.state <> 'PENDING' OR NEW.void_reason IS NOT NULL THEN
            RAISE EXCEPTION 'an approval must start pending';
        END IF;
        RETURN NEW;
    END IF;
    IF to_jsonb(NEW) - ARRAY['state', 'void_reason'] <> to_jsonb(OLD) - ARRAY['state', 'void_reason'] THEN
        RAISE EXCEPTION 'append-only: a submitted approval is immutable';
    END IF;
    IF OLD.state <> 'PENDING' OR NEW.state NOT IN ('CONSUMED', 'VOID') THEN
        RAISE EXCEPTION 'append-only: an approval cannot move from % to %', OLD.state, NEW.state;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER approval_guard BEFORE INSERT OR UPDATE ON approval
    FOR EACH ROW EXECUTE FUNCTION guard_approval();

CREATE TABLE service_watermark (
    service    text        PRIMARY KEY,
    max_seen   bigint      NOT NULL,
    gate_epoch bigint      NOT NULL,
    last_seen  timestamptz NOT NULL
);

CREATE FUNCTION guard_watermark() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.service <> OLD.service OR NEW.max_seen < OLD.max_seen THEN
        RAISE EXCEPTION 'a watermark never decreases';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER service_watermark_moves BEFORE UPDATE ON service_watermark
    FOR EACH ROW EXECUTE FUNCTION guard_watermark();

CREATE TABLE lease_ack (
    incident_id uuid,
    service     text,
    gate_epoch  bigint,
    gate_phase  text,
    acked_at    timestamptz,
    PRIMARY KEY (incident_id, service, gate_phase)
);

-- History is never changed.
CREATE TRIGGER control_log_append_only BEFORE UPDATE OR DELETE ON control_log
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER trust_document_append_only BEFORE UPDATE OR DELETE ON trust_document
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER principal_append_only BEFORE UPDATE OR DELETE ON principal
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER authority_key_append_only BEFORE UPDATE OR DELETE ON authority_key
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER key_revocation_append_only BEFORE UPDATE OR DELETE ON key_revocation
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER incident_evidence_append_only BEFORE UPDATE OR DELETE ON incident_evidence
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER lease_ack_append_only BEFORE UPDATE OR DELETE ON lease_ack
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();

-- Rows that may change are still never deleted: deleting and inserting again would reset them.
CREATE TRIGGER control_head_keep BEFORE DELETE ON control_head
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER backup_registration_keep BEFORE DELETE ON backup_registration
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER recovery_incident_keep BEFORE DELETE ON recovery_incident
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER approval_keep BEFORE DELETE ON approval
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER service_watermark_keep BEFORE DELETE ON service_watermark
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();

DO $$
DECLARE
    guarded text;
BEGIN
    FOREACH guarded IN ARRAY ARRAY[
        'control_log', 'control_head', 'trust_document', 'principal', 'authority_key', 'key_revocation',
        'backup_registration', 'recovery_incident', 'incident_evidence', 'approval', 'service_watermark',
        'lease_ack']
    LOOP
        EXECUTE format(
            'CREATE TRIGGER %I BEFORE TRUNCATE ON %I FOR EACH STATEMENT EXECUTE FUNCTION reject_mutation()',
            guarded || '_no_truncate', guarded);
    END LOOP;
END $$;

-- Named tables only, so that the runtime role gets nothing on the migration history. Updates are
-- limited to the columns that may change.
GRANT SELECT, INSERT ON control_log, control_head, trust_document, principal, authority_key, key_revocation,
    backup_registration, recovery_incident, incident_evidence, approval, service_watermark, lease_ack
    TO control_app;
GRANT UPDATE (epoch, latest_checkpoint_seq, log_seq, phase, intake, incident_id, trust_version)
    ON control_head TO control_app;
GRANT UPDATE (state, verification_digest, checkpoint_seq, verified_by) ON backup_registration TO control_app;
GRANT UPDATE (state, void_reason) ON approval TO control_app;
GRANT UPDATE (max_seen, gate_epoch, last_seen) ON service_watermark TO control_app;

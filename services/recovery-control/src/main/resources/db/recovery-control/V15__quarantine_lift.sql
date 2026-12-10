-- ADR-021: the governed lift of a quarantine.
--
-- A lift is requested by an operator, approved by one technical and one financial authority, authorized by the control
-- plane with its state key, applied by Transactions in its own database and stated as applied. Nothing here is deleted
-- or rewritten. The control plane never holds a quarantine itself: it holds the evidence of one, in incident_evidence.
--
--   lift_request        what the authorities are shown and sign. A request that a later run made stale is not
--                       replaced: a new row with another digest is appended.
--   lift_approval       one signed approval of one request. The nonce is unique across all approvals of a lift.
--   lift_authorization  at most one per finding, ever: a second lift of the same quarantine is a conflict. The columns
--                       applied_* are set once, when Transactions states that it applied the lift. An authorized lift
--                       that is not applied keeps the incident from being frozen.

CREATE TABLE lift_request (
    request_digest       char(64)    PRIMARY KEY CHECK (request_digest ~ '^[0-9a-f]{64}$'),
    incident_id          uuid        NOT NULL REFERENCES recovery_incident,
    finding_id           text        NOT NULL CHECK (finding_id ~ '^[A-Za-z0-9._+-]{1,64}$'),
    request              bytea       NOT NULL,
    quarantine_incident  uuid        NOT NULL REFERENCES recovery_incident,
    log_seq              bigint      NOT NULL
);
CREATE INDEX lift_request_finding ON lift_request (incident_id, finding_id, log_seq);

CREATE TABLE lift_approval (
    approval_id      uuid        PRIMARY KEY,
    request_digest   char(64)    NOT NULL REFERENCES lift_request,
    role             text        NOT NULL CHECK (role IN ('TECHNICAL', 'FINANCIAL')),
    principal_id     text        NOT NULL,
    key_id           text        NOT NULL,
    key_version      int         NOT NULL,
    nonce            char(32)    NOT NULL UNIQUE CHECK (nonce ~ '^[0-9a-f]{32}$'),
    statement        bytea       NOT NULL,
    signature        bytea       NOT NULL,
    statement_digest char(64)    NOT NULL,
    expires_at       timestamptz NOT NULL,
    log_seq          bigint      NOT NULL
);
CREATE INDEX lift_approval_request ON lift_approval (request_digest, role);

CREATE TABLE lift_authorization (
    incident_id          uuid        NOT NULL REFERENCES recovery_incident,
    finding_id           text        NOT NULL UNIQUE,
    request_digest       char(64)    NOT NULL UNIQUE REFERENCES lift_request,
    statement            bytea       NOT NULL,
    signature            bytea       NOT NULL,
    authorization_digest char(64)    NOT NULL,
    approvals_digest     char(64)    NOT NULL,
    log_seq              bigint      NOT NULL,
    applied_digest       char(64),
    applied_log_seq      bigint,
    PRIMARY KEY (incident_id, finding_id),
    CHECK ((applied_digest IS NULL) = (applied_log_seq IS NULL))
);

-- The application of a lift is stated once: nothing else of an authorization ever changes.
CREATE FUNCTION guard_lift_authorization() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.applied_digest IS NOT NULL THEN
        RAISE EXCEPTION 'append-only: the application of a lift is stated once';
    END IF;
    IF NEW.applied_digest IS NULL
            OR (NEW.incident_id, NEW.finding_id, NEW.request_digest, NEW.statement, NEW.signature,
                NEW.authorization_digest, NEW.approvals_digest, NEW.log_seq)
               IS DISTINCT FROM
               (OLD.incident_id, OLD.finding_id, OLD.request_digest, OLD.statement, OLD.signature,
                OLD.authorization_digest, OLD.approvals_digest, OLD.log_seq) THEN
        RAISE EXCEPTION 'append-only: an authorization of a lift changes only by being stated as applied';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER lift_authorization_guard BEFORE UPDATE ON lift_authorization
    FOR EACH ROW EXECUTE FUNCTION guard_lift_authorization();
CREATE TRIGGER lift_request_append_only BEFORE UPDATE OR DELETE ON lift_request
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER lift_approval_append_only BEFORE UPDATE OR DELETE ON lift_approval
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER lift_authorization_keep BEFORE DELETE ON lift_authorization
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();

DO $$
DECLARE
    guarded text;
BEGIN
    FOREACH guarded IN ARRAY ARRAY['lift_request', 'lift_approval', 'lift_authorization']
    LOOP
        EXECUTE format(
            'CREATE TRIGGER %I BEFORE TRUNCATE ON %I FOR EACH STATEMENT EXECUTE FUNCTION reject_mutation()',
            guarded || '_no_truncate', guarded);
    END LOOP;
END $$;

GRANT SELECT, INSERT ON lift_request, lift_approval, lift_authorization TO control_app;
GRANT UPDATE (applied_digest, applied_log_seq) ON lift_authorization TO control_app;

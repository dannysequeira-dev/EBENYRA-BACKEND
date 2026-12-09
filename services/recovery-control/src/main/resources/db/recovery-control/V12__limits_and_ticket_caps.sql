-- Evidence limits that the runtime role cannot change, and bounds on run tickets.
--
-- Limits. V7 let the control plane state the limits of an incident for its own transaction with set_config, which any
-- role that can run SQL can do as well: a runtime role could therefore lift every limit that the trigger counts. The
-- limits now live in one row of a table that the owner role owns and the runtime role can only read. The row is written
-- when the migrations run (the afterMigrate callback of this location) from the configuration that the control plane
-- validated on start, so that the application and the database always hold the same numbers. Whoever holds the owner
-- role can still change the row, as that role can change everything here; that is the limit of this protection.
--
-- The ceilings in the CHECK constraints are the hard ceilings of the configuration. A limit above them, or at zero or
-- below, is refused by the application on start and by the database again: a configuration cannot make a limit so high
-- that it no longer protects anything.
--
-- Tickets. A ticket is issued before a run reads anything, and until the run that holds it is kept the incident is not
-- eligible. Two bounds keep an abandoned or a hostile stream of tickets from growing without end:
--
--   * outstanding tickets of one scope: the tickets above the newest kept run of the scope;
--   * the tickets that one scope of one incident ever took.
--
-- Both are refused by the trigger below (RT001 and RT002) and by the application before it, which answers 409
-- RUN_TICKET_LIMIT. A refusal never makes an incident eligible: the incident stays ineligible until a run is kept under
-- its newest ticket.

CREATE TABLE recovery_limits (
    singleton                 boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    max_runs_per_scope        bigint NOT NULL CHECK (max_runs_per_scope BETWEEN 1 AND 100),
    -- Never below the size of one statement (1 MiB) and never above 256 MiB.
    max_bytes_per_incident    bigint NOT NULL CHECK (max_bytes_per_incident BETWEEN 1048576 AND 268435456),
    max_findings_per_incident bigint NOT NULL CHECK (max_findings_per_incident BETWEEN 1 AND 1000000),
    max_outstanding_tickets   bigint NOT NULL CHECK (max_outstanding_tickets BETWEEN 1 AND 20),
    max_tickets_per_scope     bigint NOT NULL CHECK (max_tickets_per_scope BETWEEN 1 AND 500),
    updated_at                timestamptz NOT NULL DEFAULT now(),
    CHECK (max_outstanding_tickets <= max_tickets_per_scope)
);

-- The provisional defaults that the owner approved. The callback replaces them with the configured values.
INSERT INTO recovery_limits (max_runs_per_scope, max_bytes_per_incident, max_findings_per_incident,
    max_outstanding_tickets, max_tickets_per_scope)
VALUES (20, 67108864, 200000, 5, 100);

CREATE TRIGGER recovery_limits_no_delete BEFORE DELETE ON recovery_limits
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER recovery_limits_no_truncate BEFORE TRUNCATE ON recovery_limits
    FOR EACH STATEMENT EXECUTE FUNCTION reject_mutation();

REVOKE ALL ON recovery_limits FROM PUBLIC;
GRANT SELECT ON recovery_limits TO control_app;

-- The limits of one incident are counted from the summary, against the row above. A missing row stops every insert.
-- The error codes are EV001 (runs of one scope), EV002 (bytes of the incident) and EV003 (findings of the incident).
CREATE OR REPLACE FUNCTION guard_evidence_limits() RETURNS trigger LANGUAGE plpgsql
    SET search_path = pg_catalog, public, pg_temp AS $$
DECLARE
    limits recovery_limits;
BEGIN
    SELECT * INTO limits FROM recovery_limits WHERE singleton;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'the evidence limits are not configured' USING ERRCODE = 'EV000';
    END IF;
    IF NEW.statement_version = 2 AND (SELECT count(*) FROM incident_evidence
            WHERE incident_id = NEW.incident_id AND run_scope = NEW.run_scope AND statement_version = 2)
            >= limits.max_runs_per_scope THEN
        RAISE EXCEPTION 'evidence limit: runs kept for one scope of an incident' USING ERRCODE = 'EV001';
    END IF;
    IF (SELECT coalesce(sum(body_bytes), 0) FROM incident_evidence WHERE incident_id = NEW.incident_id)
            + NEW.body_bytes > limits.max_bytes_per_incident THEN
        RAISE EXCEPTION 'evidence limit: bytes kept for an incident' USING ERRCODE = 'EV002';
    END IF;
    IF NEW.finding_count IS NOT NULL AND (SELECT coalesce(sum(finding_count), 0) FROM incident_evidence
            WHERE incident_id = NEW.incident_id) + NEW.finding_count > limits.max_findings_per_incident THEN
        RAISE EXCEPTION 'evidence limit: findings stated in an incident' USING ERRCODE = 'EV003';
    END IF;
    RETURN NEW;
END $$;

-- Nothing reads the session setting any more.
DROP FUNCTION evidence_limit(text, bigint);

-- The tickets of a scope are gapless and increasing, and bounded.
CREATE OR REPLACE FUNCTION guard_run_ticket() RETURNS trigger LANGUAGE plpgsql
    SET search_path = pg_catalog, public, pg_temp AS $$
DECLARE
    limits      recovery_limits;
    highest     bigint;
    newest_kept bigint;
BEGIN
    SELECT coalesce(max(run_sequence), 0) INTO highest FROM run_ticket
    WHERE incident_id = NEW.incident_id AND scope = NEW.scope;
    IF NEW.run_sequence <> highest + 1 THEN
        RAISE EXCEPTION 'a run ticket is exactly one above the highest ticket of its scope';
    END IF;
    SELECT * INTO limits FROM recovery_limits WHERE singleton;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'the ticket limits are not configured' USING ERRCODE = 'EV000';
    END IF;
    IF highest >= limits.max_tickets_per_scope THEN
        RAISE EXCEPTION 'ticket limit: tickets that one scope of an incident takes' USING ERRCODE = 'RT002';
    END IF;
    SELECT coalesce(max(run_sequence), 0) INTO newest_kept FROM incident_evidence
    WHERE incident_id = NEW.incident_id AND run_scope = NEW.scope AND statement_version = 2;
    IF highest - newest_kept >= limits.max_outstanding_tickets THEN
        RAISE EXCEPTION 'ticket limit: outstanding tickets of one scope of an incident' USING ERRCODE = 'RT001';
    END IF;
    RETURN NEW;
END $$;

-- The refusals of tickets that reached the control log. One row per entry: the control log gets the first refusal of
-- a scope and then at most one in a quarter of an hour, so that a stream of refused requests cannot grow it.
CREATE TABLE run_ticket_refusal (
    incident_id    uuid        NOT NULL REFERENCES recovery_incident,
    scope          text        NOT NULL CHECK (scope ~ '^[A-Za-z0-9._+-]{1,80}$'),
    log_seq        bigint      NOT NULL,
    limit_name     text        NOT NULL CHECK (limit_name IN ('OUTSTANDING_TICKETS', 'TICKETS_PER_SCOPE')),
    highest_ticket bigint      NOT NULL CHECK (highest_ticket >= 0),
    logged_at      timestamptz NOT NULL,
    PRIMARY KEY (incident_id, log_seq)
);
CREATE INDEX run_ticket_refusal_by_scope ON run_ticket_refusal (incident_id, scope, logged_at);

CREATE TRIGGER run_ticket_refusal_append_only BEFORE UPDATE OR DELETE ON run_ticket_refusal
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER run_ticket_refusal_no_truncate BEFORE TRUNCATE ON run_ticket_refusal
    FOR EACH STATEMENT EXECUTE FUNCTION reject_mutation();

GRANT SELECT, INSERT ON run_ticket_refusal TO control_app;

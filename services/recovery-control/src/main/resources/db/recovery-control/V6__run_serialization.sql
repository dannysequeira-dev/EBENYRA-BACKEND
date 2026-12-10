-- Findings L1, L3 and L4 of the independent review.
--
-- L1: a run is stated as ebenyra-recovery-run/2, which carries its sequence and the counters that its status
--     rests on. A run/1 that was kept earlier is a legacy run: it is kept as it is and it never counts.
-- L3: the control plane orders the runs of one scope by a ticket that it issues before the run reads anything.
--     Only the run that holds the highest ticket of its scope is kept.
-- L4: a finding identifier names one finding of one scope in the whole incident.
--
-- The CHECK constraints bind the summary columns, not the body. The control plane writes both from the same
-- parsed statement and parses the body again whenever it reads the evidence, so a runtime role that writes
-- columns that disagree with its own body is not detected here.

ALTER TABLE incident_evidence
    ADD COLUMN statement_version int,
    ADD COLUMN run_scope         text,
    ADD COLUMN run_status        text,
    ADD COLUMN run_sequence      bigint,
    -- In-flight, uncertain and inconclusive wallets: the wallets that were neither shown to agree nor to disagree.
    ADD COLUMN unexamined        bigint,
    ADD COLUMN discrepant        bigint,
    ADD COLUMN orphans           bigint,
    ADD COLUMN finding_count     bigint;

-- Rows are evidence and never change, so the backfill lifts the guard for this statement and puts it back.
ALTER TABLE incident_evidence DISABLE TRIGGER incident_evidence_append_only;
UPDATE incident_evidence
SET statement_version = 1
WHERE kind = 'RUN' AND position(convert_to('ebenyra-recovery-run/1' || chr(10), 'UTF8') IN body) = 1;
ALTER TABLE incident_evidence ENABLE TRIGGER incident_evidence_append_only;

ALTER TABLE incident_evidence
    -- Every run row says which version it is, so that a row that cannot be classified stops the migration below.
    ADD CONSTRAINT incident_evidence_run_version CHECK (
        (kind = 'RUN' AND statement_version IS NOT NULL AND statement_version IN (1, 2))
        OR (kind <> 'RUN' AND statement_version IS NULL)),
    -- Only a run/2 states a summary; a legacy run has none and a row of another kind has none.
    ADD CONSTRAINT incident_evidence_run_summary CHECK (
        CASE
            WHEN statement_version = 2 THEN run_scope IS NOT NULL AND run_status IS NOT NULL
                AND run_sequence IS NOT NULL AND unexamined IS NOT NULL AND discrepant IS NOT NULL
                AND orphans IS NOT NULL AND finding_count IS NOT NULL
            ELSE run_scope IS NULL AND run_status IS NULL AND run_sequence IS NULL AND unexamined IS NULL
                AND discrepant IS NULL AND orphans IS NULL AND finding_count IS NULL
        END),
    ADD CONSTRAINT incident_evidence_run_status_known
        CHECK (run_status IN ('PASSED', 'DISCREPANCIES', 'INCONCLUSIVE', 'FAILED')),
    ADD CONSTRAINT incident_evidence_run_sequence_positive CHECK (run_sequence >= 1),
    ADD CONSTRAINT incident_evidence_run_counts_not_negative
        CHECK (unexamined >= 0 AND discrepant >= 0 AND orphans >= 0 AND finding_count >= 0),
    -- A run that passed or found discrepancies left no wallet unexamined.
    ADD CONSTRAINT incident_evidence_run_examined
        CHECK (run_status NOT IN ('PASSED', 'DISCREPANCIES') OR unexamined = 0),
    ADD CONSTRAINT incident_evidence_run_passed_is_clean
        CHECK (run_status IS DISTINCT FROM 'PASSED' OR discrepant + orphans + finding_count = 0),
    ADD CONSTRAINT incident_evidence_run_discrepancies_found
        CHECK (run_status IS DISTINCT FROM 'DISCREPANCIES' OR (discrepant + orphans > 0 AND finding_count > 0));

-- A run sequence is used once in its scope.
CREATE UNIQUE INDEX incident_evidence_run_sequence_once
    ON incident_evidence (incident_id, run_scope, run_sequence) WHERE run_sequence IS NOT NULL;

CREATE TABLE run_ticket (
    incident_id  uuid        NOT NULL REFERENCES recovery_incident,
    scope        text        NOT NULL CHECK (scope ~ '^[A-Za-z0-9._+-]{1,80}$'),
    run_sequence bigint      NOT NULL CHECK (run_sequence >= 1),
    log_seq      bigint      NOT NULL,
    PRIMARY KEY (incident_id, scope, run_sequence)
);

-- Tickets of a scope are gapless and increasing: each is exactly one above the highest.
CREATE FUNCTION guard_run_ticket() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.run_sequence <> (SELECT coalesce(max(run_sequence), 0) + 1 FROM run_ticket
                            WHERE incident_id = NEW.incident_id AND scope = NEW.scope) THEN
        RAISE EXCEPTION 'a run ticket is exactly one above the highest ticket of its scope';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER run_ticket_sequence BEFORE INSERT ON run_ticket
    FOR EACH ROW EXECUTE FUNCTION guard_run_ticket();

-- A run is kept only under the highest ticket of its scope, and a legacy run is never kept again.
CREATE FUNCTION guard_run_evidence() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.statement_version = 1 THEN
        RAISE EXCEPTION 'a run/1 statement is no longer kept';
    END IF;
    IF NEW.statement_version = 2 AND NEW.run_sequence IS DISTINCT FROM
            (SELECT max(run_sequence) FROM run_ticket
             WHERE incident_id = NEW.incident_id AND scope = NEW.run_scope) THEN
        RAISE EXCEPTION 'a run is kept only under the highest ticket of its scope';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER incident_evidence_run_ticket BEFORE INSERT ON incident_evidence
    FOR EACH ROW EXECUTE FUNCTION guard_run_evidence();

CREATE TABLE incident_finding (
    incident_id uuid NOT NULL REFERENCES recovery_incident,
    finding_id  text NOT NULL CHECK (finding_id ~ '^[A-Za-z0-9._+-]{1,64}$'),
    scope       text NOT NULL CHECK (scope ~ '^[A-Za-z0-9._+-]{1,80}$'),
    PRIMARY KEY (incident_id, finding_id, scope)
);

-- One finding identifier belongs to one scope in the whole incident.
CREATE FUNCTION guard_incident_finding() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM incident_finding
               WHERE incident_id = NEW.incident_id AND finding_id = NEW.finding_id AND scope <> NEW.scope) THEN
        RAISE EXCEPTION 'a finding identifier is used in one scope of an incident';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER incident_finding_one_scope BEFORE INSERT ON incident_finding
    FOR EACH ROW EXECUTE FUNCTION guard_incident_finding();

CREATE TRIGGER run_ticket_append_only BEFORE UPDATE OR DELETE ON run_ticket
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER incident_finding_append_only BEFORE UPDATE OR DELETE ON incident_finding
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER run_ticket_no_truncate BEFORE TRUNCATE ON run_ticket
    FOR EACH STATEMENT EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER incident_finding_no_truncate BEFORE TRUNCATE ON incident_finding
    FOR EACH STATEMENT EXECUTE FUNCTION reject_mutation();

GRANT SELECT, INSERT ON run_ticket, incident_finding TO control_app;

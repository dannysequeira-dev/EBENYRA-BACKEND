-- N4: deciding about evidence must not read the statements again. N3 part 1: a declared scope list.
--
-- N4. A statement can be a megabyte and an incident keeps many. Until now every submission parsed every kept
-- statement again. The summary columns below say what each statement says, so that the control plane reads the
-- summary and parses only the statement that was just submitted. The summary is written by the control plane from the
-- same parsed statement as the body. A CHECK binds the columns to each other, not to the body, so a runtime role that
-- wrote both could make them disagree. The binding that an authority is shown is built from the statements and is
-- compared with the summary before it is served, so such a disagreement is refused there (fail closed).
--
-- The limits of one incident are counted again by a trigger. The control plane sets the configured limits for its
-- transaction (ebenyra.evidence_max_*); without them the trigger applies the defaults. The numbers are technical
-- limits that need an owner decision.
--
-- N3. A restore may declare the scopes that the recovery runs must cover. The list is what the operator declared; it
-- is signed into the evidence digest. It is not an authoritative list of the scopes that exist.

-- ---------------------------------------------------------------------------------------------------------------
-- N3: the declared scope list. NULL means that none was declared.
-- ---------------------------------------------------------------------------------------------------------------

CREATE FUNCTION valid_scope_list(scopes text[]) RETURNS boolean LANGUAGE sql IMMUTABLE AS $$
    SELECT scopes IS NULL OR (
        cardinality(scopes) BETWEEN 1 AND 200
        AND NOT EXISTS (SELECT 1 FROM unnest(scopes) AS s WHERE s IS NULL OR s !~ '^[A-Za-z0-9._+-]{1,80}$')
        AND (SELECT count(DISTINCT s) FROM unnest(scopes) AS s) = cardinality(scopes)
        -- Kept in the one order that the canonical document uses, so that a list has one text.
        AND scopes = (SELECT array_agg(s ORDER BY s COLLATE "C") FROM unnest(scopes) AS s))
$$;

ALTER TABLE recovery_incident
    ADD COLUMN restore_scopes text[],
    ADD CONSTRAINT recovery_incident_scopes_valid CHECK (valid_scope_list(restore_scopes)),
    ADD CONSTRAINT recovery_incident_scopes_need_restore
        CHECK (restore_scopes IS NULL OR (restored_services IS NOT NULL AND cardinality(restored_services) > 0));

CREATE OR REPLACE FUNCTION guard_incident() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    head control_head;
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.restore_checkpoint_seq IS NOT NULL OR NEW.restored_services IS NOT NULL
                OR NEW.restore_scopes IS NOT NULL
                OR NEW.evidence_digest IS NOT NULL OR NEW.control_head_at_freeze IS NOT NULL
                OR NEW.reopened_log_seq IS NOT NULL THEN
            RAISE EXCEPTION 'an incident must start without progress';
        END IF;
        RETURN NEW;
    END IF;
    IF NEW.incident_id <> OLD.incident_id OR NEW.epoch <> OLD.epoch OR NEW.reason <> OLD.reason
            OR NEW.initiated_by <> OLD.initiated_by OR NEW.initiated_at <> OLD.initiated_at THEN
        RAISE EXCEPTION 'the origin of an incident is immutable';
    END IF;
    IF OLD.reopened_log_seq IS NOT NULL THEN
        RAISE EXCEPTION 'a reopened incident is immutable';
    END IF;
    SELECT * INTO head FROM control_head WHERE singleton;
    IF head.incident_id IS DISTINCT FROM OLD.incident_id OR head.epoch IS DISTINCT FROM OLD.epoch THEN
        RAISE EXCEPTION 'only the current incident changes';
    END IF;
    -- The scope list is part of the declaration: declared once, with it, while fenced.
    IF ROW(NEW.restore_checkpoint_seq, NEW.restored_services, NEW.restore_scopes)
            IS DISTINCT FROM ROW(OLD.restore_checkpoint_seq, OLD.restored_services, OLD.restore_scopes)
            AND NOT (OLD.restored_services IS NULL AND NEW.restored_services IS NOT NULL
                AND head.phase = 'FENCED') THEN
        RAISE EXCEPTION 'a restore is declared once, while fenced';
    END IF;
    IF ROW(NEW.evidence_digest, NEW.control_head_at_freeze)
            IS DISTINCT FROM ROW(OLD.evidence_digest, OLD.control_head_at_freeze) THEN
        IF OLD.evidence_digest IS NULL THEN
            IF head.phase <> 'RECONCILING' OR NEW.restored_services IS NULL THEN
                RAISE EXCEPTION 'evidence is frozen after reconciliation';
            END IF;
        ELSIF NEW.evidence_digest IS NOT NULL OR head.phase <> 'AWAITING_AUTHORIZATION' THEN
            RAISE EXCEPTION 'frozen evidence is never rewritten, only cleared while awaiting';
        END IF;
    END IF;
    IF NEW.reopened_log_seq IS DISTINCT FROM OLD.reopened_log_seq
            AND (head.phase <> 'AWAITING_AUTHORIZATION' OR NEW.evidence_digest IS NULL) THEN
        RAISE EXCEPTION 'an incident is reopened only while awaiting authorization';
    END IF;
    RETURN NEW;
END $$;

GRANT UPDATE (restore_scopes) ON recovery_incident TO control_app;

-- ---------------------------------------------------------------------------------------------------------------
-- N4: the summary of each statement.
-- ---------------------------------------------------------------------------------------------------------------

ALTER TABLE incident_evidence
    ADD COLUMN item_type            text,
    ADD COLUMN body_bytes           integer,
    ADD COLUMN statement_epoch      bigint,
    -- A run (legacy runs have these too, except what a run/1 never stated).
    ADD COLUMN run_id               text,
    ADD COLUMN run_digest           char(64),
    ADD COLUMN run_checkpoint       bigint,
    ADD COLUMN consistent           bigint,
    ADD COLUMN in_flight            bigint,
    ADD COLUMN uncertain            bigint,
    ADD COLUMN inconclusive         bigint,
    -- A quarantine, and the statement that it was applied.
    ADD COLUMN finding_id           text,
    ADD COLUMN proposal             char(64),
    ADD COLUMN q_category           text,
    ADD COLUMN q_subject            text,
    ADD COLUMN q_expected_operation text,
    ADD COLUMN q_intent_hash        char(64),
    ADD COLUMN q_scope              text,
    -- A reassertion step and an escalation: the command is owner, operation and step.
    ADD COLUMN cmd_owner            text,
    ADD COLUMN cmd_operation        text,
    ADD COLUMN cmd_step             text,
    ADD COLUMN step_outcome         text,
    ADD COLUMN escalation_id        text,
    ADD COLUMN escalation_reason    text,
    ADD COLUMN review_disposition   text,
    -- A reassertion pass, and the pass that resolved an escalation.
    ADD COLUMN pass_no              integer,
    ADD COLUMN pass_scope           text,
    ADD COLUMN progressed           bigint,
    ADD COLUMN retrying             bigint,
    ADD COLUMN escalations_stated   bigint,
    ADD COLUMN escalations_digest   char(64);

-- Replaced below, once the legacy runs have the columns that it now requires of them.
ALTER TABLE incident_evidence DROP CONSTRAINT incident_evidence_run_summary;

CREATE TABLE run_finding (
    incident_id uuid NOT NULL,
    kind        text NOT NULL DEFAULT 'RUN' CHECK (kind = 'RUN'),
    run_key     text NOT NULL,
    finding_id  text NOT NULL CHECK (finding_id ~ '^[A-Za-z0-9._+-]{1,64}$'),
    finding_kind text NOT NULL CHECK (finding_kind ~ '^[A-Z_]{1,40}$'),
    proposal    text NOT NULL CHECK (proposal ~ '^(-|[0-9a-f]{64})$'),
    PRIMARY KEY (incident_id, run_key, finding_id),
    FOREIGN KEY (incident_id, kind, run_key) REFERENCES incident_evidence (incident_id, kind, item_key)
);
CREATE INDEX run_finding_by_finding ON run_finding (incident_id, finding_id);

-- Rows are evidence and never change, so the backfill lifts the guard for these statements and puts it back.
ALTER TABLE incident_evidence DISABLE TRIGGER incident_evidence_append_only;

-- The value of a field in the head of a statement. Fields come in a fixed order and the fixed ones of every kind
-- are within the first bytes; the findings of a run follow them and are read separately below.
CREATE FUNCTION pg_temp.field(statement bytea, field_name text) RETURNS text LANGUAGE sql IMMUTABLE AS $$
    SELECT (regexp_match(convert_from(substring(statement FROM 1 FOR 4096), 'UTF8'),
                         '^' || field_name || E'=([^\n]*)$', 'n'))[1]
$$;

UPDATE incident_evidence SET
    body_bytes      = octet_length(body),
    statement_epoch = pg_temp.field(body, 'epoch')::bigint,
    item_type       = CASE split_part(convert_from(substring(body FROM 1 FOR 64), 'UTF8'), E'\n', 1)
        WHEN 'ebenyra-recovery-run/1' THEN 'RUN'
        WHEN 'ebenyra-recovery-run/2' THEN 'RUN'
        WHEN 'ebenyra-recovery-quarantine/2' THEN 'QUARANTINE'
        WHEN 'ebenyra-recovery-quarantine-applied/1' THEN 'QUARANTINE_APPLIED'
        WHEN 'ebenyra-recovery-reassertion/1' THEN 'REASSERTION_STEP'
        WHEN 'ebenyra-recovery-reassertion-pass/1' THEN 'REASSERTION_PASS'
        WHEN 'ebenyra-recovery-escalation/1' THEN 'ESCALATION'
        WHEN 'ebenyra-recovery-escalation-resolution/1' THEN 'ESCALATION_RESOLUTION'
        WHEN 'ebenyra-recovery-escalation-review/1' THEN 'ESCALATION_REVIEW'
    END;

UPDATE incident_evidence SET
    run_id         = pg_temp.field(body, 'run-id'),
    run_digest     = pg_temp.field(body, 'run-digest'),
    run_checkpoint = pg_temp.field(body, 'checkpoint-sequence')::bigint,
    consistent     = pg_temp.field(body, 'consistent')::bigint,
    in_flight      = pg_temp.field(body, 'in-flight')::bigint,
    uncertain      = pg_temp.field(body, 'uncertain')::bigint,
    inconclusive   = pg_temp.field(body, 'inconclusive')::bigint,
    -- A run/1 states no summary of its own: its scope, status and finding count are read from its statement.
    run_scope      = CASE WHEN statement_version = 1 THEN pg_temp.field(body, 'scope') ELSE run_scope END,
    run_status     = CASE WHEN statement_version = 1 THEN pg_temp.field(body, 'status') ELSE run_status END,
    finding_count  = CASE WHEN statement_version = 1
        THEN regexp_count(convert_from(body, 'UTF8'), '^finding=', 1, 'n') ELSE finding_count END
WHERE item_type = 'RUN';

UPDATE incident_evidence SET
    finding_id           = pg_temp.field(body, 'finding-id'),
    q_category           = pg_temp.field(body, 'category'),
    q_subject            = pg_temp.field(body, 'subject'),
    q_expected_operation = pg_temp.field(body, 'expected-operation'),
    q_intent_hash        = pg_temp.field(body, 'intent-hash'),
    q_scope              = pg_temp.field(body, 'scope')
WHERE item_type = 'QUARANTINE';

-- The proposal is the digest of the four values, as the quarantine states it.
UPDATE incident_evidence SET
    proposal = encode(sha256(convert_to(
        q_category || ':' || q_subject || ':' || q_expected_operation || ':' || q_intent_hash, 'UTF8')), 'hex')
WHERE item_type = 'QUARANTINE';

UPDATE incident_evidence SET
    finding_id = pg_temp.field(body, 'finding-id'),
    proposal   = pg_temp.field(body, 'proposal')
WHERE item_type = 'QUARANTINE_APPLIED';

UPDATE incident_evidence SET
    cmd_owner     = pg_temp.field(body, 'owner'),
    cmd_operation = pg_temp.field(body, 'operation'),
    cmd_step      = pg_temp.field(body, 'step'),
    step_outcome  = pg_temp.field(body, 'outcome')
WHERE item_type = 'REASSERTION_STEP';

UPDATE incident_evidence SET
    pass_no            = pg_temp.field(body, 'pass')::integer,
    pass_scope         = pg_temp.field(body, 'scope'),
    progressed         = pg_temp.field(body, 'progressed')::bigint,
    retrying           = pg_temp.field(body, 'retrying')::bigint,
    escalations_stated = pg_temp.field(body, 'escalations')::bigint,
    escalations_digest = pg_temp.field(body, 'escalations-digest')
WHERE item_type = 'REASSERTION_PASS';

UPDATE incident_evidence SET
    escalation_id     = pg_temp.field(body, 'escalation-id'),
    cmd_owner         = pg_temp.field(body, 'owner'),
    cmd_operation     = pg_temp.field(body, 'operation'),
    cmd_step          = pg_temp.field(body, 'step'),
    escalation_reason = pg_temp.field(body, 'reason')
WHERE item_type = 'ESCALATION';

UPDATE incident_evidence SET
    escalation_id = pg_temp.field(body, 'escalation-id'),
    pass_no       = pg_temp.field(body, 'pass')::integer
WHERE item_type = 'ESCALATION_RESOLUTION';

UPDATE incident_evidence SET
    escalation_id      = pg_temp.field(body, 'escalation-id'),
    review_disposition = pg_temp.field(body, 'disposition')
WHERE item_type = 'ESCALATION_REVIEW';

-- The findings of every run kept so far, legacy runs too: each finding is three consecutive lines.
INSERT INTO run_finding (incident_id, run_key, finding_id, finding_kind, proposal)
SELECT e.incident_id, e.item_key, found[1], found[2], found[3]
FROM incident_evidence e,
    LATERAL regexp_matches(convert_from(e.body, 'UTF8'),
        E'^finding=([^\n]*)\nfinding-kind=([^\n]*)\nfinding-proposal=([^\n]*)$', 'gn') AS found
WHERE e.item_type = 'RUN';

ALTER TABLE incident_evidence ENABLE TRIGGER incident_evidence_append_only;

-- A statement that no row can be classified for stops the migration here: it would otherwise be unreadable.
ALTER TABLE incident_evidence
    ALTER COLUMN item_type SET NOT NULL,
    ALTER COLUMN body_bytes SET NOT NULL,
    ALTER COLUMN statement_epoch SET NOT NULL;

-- A run/1 now states the scope, the status and the number of its findings, but still no sequence and no counters.
ALTER TABLE incident_evidence
    ADD CONSTRAINT incident_evidence_run_summary CHECK (
        CASE
            WHEN statement_version = 2 THEN run_scope IS NOT NULL AND run_status IS NOT NULL
                AND run_sequence IS NOT NULL AND unexamined IS NOT NULL AND discrepant IS NOT NULL
                AND orphans IS NOT NULL AND finding_count IS NOT NULL
                AND consistent IS NOT NULL AND in_flight IS NOT NULL AND uncertain IS NOT NULL
                AND inconclusive IS NOT NULL
                AND unexamined = in_flight + uncertain + inconclusive
            WHEN statement_version = 1 THEN run_scope IS NOT NULL AND run_status IS NOT NULL
                AND finding_count IS NOT NULL
                AND run_sequence IS NULL AND unexamined IS NULL AND discrepant IS NULL AND orphans IS NULL
                AND consistent IS NULL AND in_flight IS NULL AND uncertain IS NULL AND inconclusive IS NULL
            ELSE run_scope IS NULL AND run_status IS NULL AND run_sequence IS NULL AND unexamined IS NULL
                AND discrepant IS NULL AND orphans IS NULL AND finding_count IS NULL
        END);

ALTER TABLE incident_evidence
    ADD CONSTRAINT incident_evidence_type_kind CHECK (
        (item_type = 'RUN' AND kind = 'RUN')
        OR (item_type IN ('QUARANTINE', 'QUARANTINE_APPLIED') AND kind = 'QUARANTINE')
        OR (item_type IN ('REASSERTION_STEP', 'REASSERTION_PASS') AND kind = 'REASSERTION')
        OR (item_type IN ('ESCALATION', 'ESCALATION_RESOLUTION', 'ESCALATION_REVIEW') AND kind = 'ESCALATION')),
    -- The size of a statement is the one of the parser, and it is the real size of the body.
    ADD CONSTRAINT incident_evidence_body_bytes
        CHECK (body_bytes BETWEEN 1 AND 1048576 AND body_bytes = octet_length(body)),
    -- Each type says what its decisions read.
    ADD CONSTRAINT incident_evidence_summary_complete CHECK (
        CASE item_type
            WHEN 'RUN' THEN run_id IS NOT NULL AND run_digest IS NOT NULL AND run_checkpoint IS NOT NULL
            WHEN 'QUARANTINE' THEN finding_id IS NOT NULL AND proposal IS NOT NULL AND q_category IS NOT NULL
                AND q_subject IS NOT NULL AND q_expected_operation IS NOT NULL AND q_intent_hash IS NOT NULL
                AND q_scope IS NOT NULL
            WHEN 'QUARANTINE_APPLIED' THEN finding_id IS NOT NULL AND proposal IS NOT NULL
            WHEN 'REASSERTION_STEP' THEN cmd_owner IS NOT NULL AND cmd_operation IS NOT NULL
                AND cmd_step IS NOT NULL AND step_outcome IS NOT NULL
            WHEN 'REASSERTION_PASS' THEN pass_no IS NOT NULL AND pass_scope IS NOT NULL AND progressed IS NOT NULL
                AND retrying IS NOT NULL AND escalations_stated IS NOT NULL AND escalations_digest IS NOT NULL
            WHEN 'ESCALATION' THEN escalation_id IS NOT NULL AND cmd_owner IS NOT NULL
                AND cmd_operation IS NOT NULL AND cmd_step IS NOT NULL AND escalation_reason IS NOT NULL
            WHEN 'ESCALATION_RESOLUTION' THEN escalation_id IS NOT NULL AND pass_no IS NOT NULL
            WHEN 'ESCALATION_REVIEW' THEN escalation_id IS NOT NULL AND review_disposition IS NOT NULL
        END);

-- A quarantine is found by the subject that it isolates.
CREATE INDEX incident_evidence_quarantine_subject ON incident_evidence (incident_id, q_subject)
    WHERE item_type = 'QUARANTINE';

-- A run row has all the findings that it states: checked at commit, once its findings are written.
CREATE FUNCTION require_run_findings() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (SELECT count(*) FROM run_finding WHERE incident_id = NEW.incident_id AND run_key = NEW.item_key)
            <> NEW.finding_count THEN
        RAISE EXCEPTION 'a run states % findings and its findings are not all recorded', NEW.finding_count;
    END IF;
    RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER incident_evidence_findings_recorded AFTER INSERT ON incident_evidence
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW WHEN (NEW.statement_version = 2)
    EXECUTE FUNCTION require_run_findings();

-- ---------------------------------------------------------------------------------------------------------------
-- N4: the limits of one incident, counted from the summary and never from the statements.
-- ---------------------------------------------------------------------------------------------------------------

CREATE FUNCTION evidence_limit(setting text, fallback bigint) RETURNS bigint LANGUAGE sql STABLE AS $$
    SELECT coalesce(nullif(current_setting(setting, true), '')::bigint, fallback)
$$;

-- The error codes are EV001 (runs of one scope), EV002 (bytes of the incident) and EV003 (findings of the incident).
CREATE FUNCTION guard_evidence_limits() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.statement_version = 2 AND (SELECT count(*) FROM incident_evidence
            WHERE incident_id = NEW.incident_id AND run_scope = NEW.run_scope AND statement_version = 2)
            >= evidence_limit('ebenyra.evidence_max_runs_per_scope', 20) THEN
        RAISE EXCEPTION 'evidence limit: runs kept for one scope of an incident' USING ERRCODE = 'EV001';
    END IF;
    IF (SELECT coalesce(sum(body_bytes), 0) FROM incident_evidence WHERE incident_id = NEW.incident_id)
            + NEW.body_bytes > evidence_limit('ebenyra.evidence_max_bytes_per_incident', 67108864) THEN
        RAISE EXCEPTION 'evidence limit: bytes kept for an incident' USING ERRCODE = 'EV002';
    END IF;
    IF NEW.finding_count IS NOT NULL AND (SELECT coalesce(sum(finding_count), 0) FROM incident_evidence
            WHERE incident_id = NEW.incident_id) + NEW.finding_count
            > evidence_limit('ebenyra.evidence_max_findings_per_incident', 200000) THEN
        RAISE EXCEPTION 'evidence limit: findings stated in an incident' USING ERRCODE = 'EV003';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER incident_evidence_limits BEFORE INSERT ON incident_evidence
    FOR EACH ROW EXECUTE FUNCTION guard_evidence_limits();

-- A refused submission is entered here and in the control log. An incident with an entry is never eligible.
CREATE TABLE evidence_limit_breach (
    incident_id       uuid     NOT NULL REFERENCES recovery_incident,
    log_seq           bigint   NOT NULL,
    limit_name        text     NOT NULL CHECK (limit_name IN ('RUNS_PER_SCOPE', 'BYTES_PER_INCIDENT',
                                                              'FINDINGS_PER_INCIDENT')),
    scope             text,
    submission_digest char(64) NOT NULL,
    PRIMARY KEY (incident_id, log_seq)
);

CREATE TRIGGER run_finding_append_only BEFORE UPDATE OR DELETE ON run_finding
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER evidence_limit_breach_append_only BEFORE UPDATE OR DELETE ON evidence_limit_breach
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER run_finding_no_truncate BEFORE TRUNCATE ON run_finding
    FOR EACH STATEMENT EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER evidence_limit_breach_no_truncate BEFORE TRUNCATE ON evidence_limit_breach
    FOR EACH STATEMENT EXECUTE FUNCTION reject_mutation();

GRANT SELECT, INSERT ON run_finding, evidence_limit_breach TO control_app;

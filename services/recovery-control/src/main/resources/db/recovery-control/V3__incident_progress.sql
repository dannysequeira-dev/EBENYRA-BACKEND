-- An incident row records the progress of its recovery: the declared restore, the frozen evidence and
-- the reopening. The first migration gave the runtime role no update on it. These columns, and only
-- these, may now change, each once in its phase and only for the incident that the head names.

ALTER TABLE recovery_incident
    -- On the clock of the control plane, which measures the fencing deadline.
    ADD COLUMN initiated_at timestamptz NOT NULL DEFAULT now(),
    -- The log entry that the frozen evidence, and so each approval, names.
    ADD COLUMN control_head_at_freeze text,
    ADD CONSTRAINT recovery_incident_freeze_complete
        CHECK ((evidence_digest IS NULL) = (control_head_at_freeze IS NULL)),
    -- Nothing declared; nothing restored; or a checkpoint together with the databases it restores.
    ADD CONSTRAINT recovery_incident_restore_complete
        CHECK (CASE
            WHEN restored_services IS NULL THEN restore_checkpoint_seq IS NULL
            ELSE (restore_checkpoint_seq IS NULL) = (cardinality(restored_services) = 0)
                AND restored_services <@ ARRAY['ledger', 'wallet', 'transactions', 'reconciliation']
        END),
    ADD CONSTRAINT recovery_incident_reopen_needs_evidence
        CHECK (reopened_log_seq IS NULL OR evidence_digest IS NOT NULL);

CREATE FUNCTION guard_incident() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    head control_head;
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.restore_checkpoint_seq IS NOT NULL OR NEW.restored_services IS NOT NULL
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
    IF ROW(NEW.restore_checkpoint_seq, NEW.restored_services)
            IS DISTINCT FROM ROW(OLD.restore_checkpoint_seq, OLD.restored_services)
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

CREATE TRIGGER recovery_incident_guard BEFORE INSERT OR UPDATE ON recovery_incident
    FOR EACH ROW EXECUTE FUNCTION guard_incident();

GRANT UPDATE (restore_checkpoint_seq, restored_services, evidence_digest, control_head_at_freeze, reopened_log_seq)
    ON recovery_incident TO control_app;

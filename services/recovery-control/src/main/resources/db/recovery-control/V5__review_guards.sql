-- Forward corrections from the review of the control plane.

-- The watermark floor belongs to one epoch. A declared restore moves the counter of a service back,
-- so a floor over all epochs would stay above a restored service for ever. A row is now one service
-- in one epoch, and a row never moves to another epoch. Rows that existed before keep their value
-- under the epoch that they last recorded.
ALTER TABLE service_watermark RENAME COLUMN gate_epoch TO floor_epoch;
ALTER TABLE service_watermark DROP CONSTRAINT service_watermark_pkey;
ALTER TABLE service_watermark ADD CONSTRAINT service_watermark_pkey PRIMARY KEY (service, floor_epoch);
REVOKE UPDATE (floor_epoch) ON service_watermark FROM control_app;

CREATE OR REPLACE FUNCTION guard_watermark() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.service <> OLD.service OR NEW.floor_epoch <> OLD.floor_epoch OR NEW.max_seen < OLD.max_seen THEN
        RAISE EXCEPTION 'a watermark never decreases and keeps its epoch';
    END IF;
    RETURN NEW;
END $$;

-- Two spellings of one subject string are one subject. This does not show that two strings are two
-- people.
CREATE UNIQUE INDEX principal_subject_normalised ON principal (lower(normalize(subject, NFC)));

-- Which transaction consumed an approval, so that an opening can require its own two.
ALTER TABLE approval ADD COLUMN consumed_xact xid8;

CREATE OR REPLACE FUNCTION guard_approval() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.state <> 'PENDING' OR NEW.void_reason IS NOT NULL THEN
            RAISE EXCEPTION 'an approval must start pending';
        END IF;
        NEW.consumed_xact := NULL;
        RETURN NEW;
    END IF;
    IF to_jsonb(NEW) - ARRAY['state', 'void_reason', 'consumed_xact']
            <> to_jsonb(OLD) - ARRAY['state', 'void_reason', 'consumed_xact'] THEN
        RAISE EXCEPTION 'append-only: a submitted approval is immutable';
    END IF;
    IF OLD.state <> 'PENDING' OR NEW.state NOT IN ('CONSUMED', 'VOID') THEN
        RAISE EXCEPTION 'append-only: an approval cannot move from % to %', OLD.state, NEW.state;
    END IF;
    -- Whatever the writer supplied.
    NEW.consumed_xact := CASE WHEN NEW.state = 'CONSUMED' THEN pg_current_xact_id() END;
    RETURN NEW;
END $$;

-- An opening needs the two approvals of its incident, one of each role, consumed by its own
-- transaction. This stops a mistake of the application. It checks no signature: a runtime role that
-- writes two rows of its own satisfies it, and every service verifies both approvals itself.
CREATE FUNCTION require_two_authorities_to_open() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT (SELECT count(*) = 2 AND count(DISTINCT role) = 2 FROM approval
            WHERE incident_id = NEW.incident_id AND state = 'CONSUMED'
                AND consumed_xact = pg_current_xact_id()) THEN
        RAISE EXCEPTION 'the control head opens only by consuming one approval of each role for its incident';
    END IF;
    RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER control_head_opens AFTER UPDATE ON control_head
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
    WHEN (NEW.phase = 'OPEN' AND OLD.phase <> 'OPEN')
    EXECUTE FUNCTION require_two_authorities_to_open();

CREATE FUNCTION require_incident_of_epoch() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM recovery_incident
                   WHERE incident_id = NEW.incident_id AND epoch = NEW.epoch) THEN
        RAISE EXCEPTION 'a new epoch needs its incident';
    END IF;
    RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER control_head_epoch_incident AFTER UPDATE ON control_head
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
    WHEN (NEW.epoch <> OLD.epoch)
    EXECUTE FUNCTION require_incident_of_epoch();

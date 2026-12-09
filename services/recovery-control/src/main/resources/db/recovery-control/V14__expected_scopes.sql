-- N3 part 2 (ADR-022, option 2): the scopes that a backup manifest of the third format states, and how a restore came by
-- them.
--
-- An ebenyra-backup/3 manifest states the scopes (tenant.book) that its set held. They are kept inside the manifest
-- bytes, which are immutable and are read again through the canonical reader every time, so no second copy of them is
-- kept for a checkpoint. A restore copies them into its incident at the moment it is declared, together with where they
-- came from, because the evidence that the authorities sign must not change when another checkpoint is registered later.
--
--   restore_scope_basis      NULL when no manifest of the third format is involved (an ebenyra-backup/2 set, or no
--                            set that states scopes), MANIFEST when the declared checkpoint states them, FLOOR when it
--                            does not (a second manifest, or nothing is restored) but the newest registered set that
--                            does is the least that must be covered.
--   restore_expected_scopes  the scopes, sorted and without duplicates; an empty array when the manifest states none.
--                            NULL exactly when the basis is NULL.

CREATE FUNCTION valid_expected_scopes(basis text, scopes text[]) RETURNS boolean LANGUAGE sql IMMUTABLE AS $$
    SELECT CASE
        WHEN basis IS NULL THEN scopes IS NULL
        ELSE basis IN ('MANIFEST', 'FLOOR') AND scopes IS NOT NULL
            AND coalesce(cardinality(scopes), 0) BETWEEN 0 AND 200
            AND NOT EXISTS (SELECT 1 FROM unnest(scopes) AS s WHERE s IS NULL OR s !~ '^[0-9a-f-]{36}[.][0-9a-f-]{36}$')
            AND (SELECT count(DISTINCT s) FROM unnest(scopes) AS s) = coalesce(cardinality(scopes), 0)
            AND scopes = coalesce((SELECT array_agg(s ORDER BY s COLLATE "C") FROM unnest(scopes) AS s), '{}')
    END
$$;

ALTER TABLE recovery_incident
    ADD COLUMN restore_scope_basis text,
    ADD COLUMN restore_expected_scopes text[],
    ADD CONSTRAINT recovery_incident_expected_scopes_valid
        CHECK (valid_expected_scopes(restore_scope_basis, restore_expected_scopes)),
    -- A restore that names a checkpoint states it from its manifest; nothing restored has no manifest of its own.
    ADD CONSTRAINT recovery_incident_basis_needs_declaration
        CHECK (restore_scope_basis IS NULL OR restored_services IS NOT NULL),
    ADD CONSTRAINT recovery_incident_manifest_basis_needs_restore
        CHECK (restore_scope_basis IS DISTINCT FROM 'MANIFEST' OR restore_checkpoint_seq IS NOT NULL);

-- The guard of V7 with the two new columns: part of the declaration, written once with it, while fenced.
CREATE OR REPLACE FUNCTION guard_incident() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    head control_head;
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.restore_checkpoint_seq IS NOT NULL OR NEW.restored_services IS NOT NULL
                OR NEW.restore_scopes IS NOT NULL
                OR NEW.restore_scope_basis IS NOT NULL OR NEW.restore_expected_scopes IS NOT NULL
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
    IF ROW(NEW.restore_checkpoint_seq, NEW.restored_services, NEW.restore_scopes,
            NEW.restore_scope_basis, NEW.restore_expected_scopes)
            IS DISTINCT FROM ROW(OLD.restore_checkpoint_seq, OLD.restored_services, OLD.restore_scopes,
                OLD.restore_scope_basis, OLD.restore_expected_scopes)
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

GRANT UPDATE (restore_scope_basis, restore_expected_scopes) ON recovery_incident TO control_app;

-- The CHECK constraint calls this function as the runtime role, and V11 removed the default right of PUBLIC to execute
-- functions, so the right is granted by name. (V7 and V10 predate that change.)
GRANT EXECUTE ON FUNCTION valid_expected_scopes(text, text[]) TO control_app;

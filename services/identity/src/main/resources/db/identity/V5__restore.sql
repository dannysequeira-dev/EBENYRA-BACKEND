-- C3 clarification 15 and A-STF-17.

-- A new epoch admits only status and imports until what S01 holds of the time after the backup is imported.
-- restored_position is the last fact that the store held when the epoch was opened.
ALTER TABLE identity_head
    ADD COLUMN imported_epoch    bigint,
    ADD COLUMN restored_position bigint NOT NULL DEFAULT 0;
UPDATE identity_head SET imported_epoch = opened_epoch, restored_position = fact_position;
ALTER TABLE identity_head ALTER COLUMN imported_epoch SET NOT NULL;

-- The newest tenant recovery key that S01 had seen. It never goes back.
CREATE TABLE recovery_key_witness (
    tenant_id   uuid    PRIMARY KEY REFERENCES tenant_access (tenant_id),
    version     integer NOT NULL CHECK (version >= 1),
    fingerprint text    NOT NULL CHECK (fingerprint ~ '^[0-9a-f]{64}$')
);
CREATE TRIGGER recovery_key_witness_keep BEFORE DELETE ON recovery_key_witness
    FOR EACH ROW EXECUTE FUNCTION identity_refuse();
GRANT SELECT, INSERT ON recovery_key_witness TO identity_app;
GRANT UPDATE (version, fingerprint) ON recovery_key_witness TO identity_app;
GRANT SELECT ON recovery_key_witness TO identity_backup, identity_ro;
GRANT UPDATE (imported_epoch, restored_position) ON identity_head TO identity_app;

-- An enrolment after a reset takes the mailed token and this code, which the approver hands over.
ALTER TABLE invitation ADD COLUMN handover_digest text CHECK (handover_digest ~ '^[0-9a-f]{64}$');

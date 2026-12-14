-- ADR-024: a command receipt states which operation and which intent it was recorded for, so that the
-- owner can answer, read only, whether a command key holds the receipt of one named operation.
-- Both columns are written in the transaction that creates the receipt, before the response is stored;
-- from then on the receipt is immutable (guard_receipt_update). A receipt older than this migration has
-- neither, and the owner reports it as unrecorded: it never guesses an identity.
ALTER TABLE command_receipt
    ADD COLUMN operation_id uuid,
    ADD COLUMN intent_hash  char(64) CHECK (intent_hash ~ '^[0-9a-f]{64}$'),
    ADD CONSTRAINT command_receipt_identity_together CHECK ((operation_id IS NULL) = (intent_hash IS NULL));

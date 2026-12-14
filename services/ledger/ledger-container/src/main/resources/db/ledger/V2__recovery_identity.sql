-- ADR-019: the Ledger protects itself when another database has been restored.

-- The fingerprint of the original intent behind an operation. NULL only for journals older than this.
ALTER TABLE journal ADD COLUMN intent_hash char(64);
-- The reservation that a settlement journal settles. NULL for every other journal.
ALTER TABLE journal ADD COLUMN reservation_id uuid;

-- One settlement per reservation, whatever operation asks for it.
CREATE UNIQUE INDEX journal_one_settlement ON journal (tenant_id, book_id, reservation_id)
    WHERE reservation_id IS NOT NULL AND reversal_of IS NULL;

CREATE FUNCTION guard_journal_identity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.intent_hash IS NULL OR NEW.intent_hash !~ '^[0-9a-f]{64}$' THEN
        RAISE EXCEPTION 'journal % has no intent fingerprint', NEW.id;
    END IF;
    IF NEW.reversal_of IS NOT NULL AND NEW.reservation_id IS NOT NULL THEN
        RAISE EXCEPTION 'journal % is a reversal and settles no reservation', NEW.id;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER journal_identity BEFORE INSERT ON journal
    FOR EACH ROW EXECUTE FUNCTION guard_journal_identity();

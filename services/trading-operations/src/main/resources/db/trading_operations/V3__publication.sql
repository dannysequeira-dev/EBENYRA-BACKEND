-- S13: an instruction may publish what it prices. It is then settled once by the publication owner's answer, and one
-- instruction at a time is in flight for a profile and event.
ALTER TABLE trading_instruction DROP CONSTRAINT trading_instruction_state_check;
ALTER TABLE trading_instruction ADD CONSTRAINT trading_instruction_state_check
    CHECK (state IN ('RECEIVED', 'CALCULATED', 'REJECTED', 'PUBLICATION_PENDING', 'APPLIED', 'FAILED'));

ALTER TABLE trading_instruction DROP CONSTRAINT trading_instruction_decision;
ALTER TABLE trading_instruction ADD CONSTRAINT trading_instruction_decision CHECK (
    (state = 'RECEIVED') = (decided_at IS NULL)
    AND (state IN ('REJECTED', 'FAILED')) = (refusal_code IS NOT NULL)
    AND (state IN ('CALCULATED', 'PUBLICATION_PENDING', 'APPLIED', 'FAILED'))
        = (generation_id IS NOT NULL AND prices IS NOT NULL));

CREATE OR REPLACE FUNCTION trading_guard_decision() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (NEW.id, NEW.tenant_id, NEW.book_id, NEW.idempotency_key, NEW.received_at, NEW.content::text)
            IS DISTINCT FROM
            (OLD.id, OLD.tenant_id, OLD.book_id, OLD.idempotency_key, OLD.received_at, OLD.content::text) THEN
        RAISE EXCEPTION 'an instruction is never rewritten';
    END IF;
    IF OLD.state = 'RECEIVED' AND NEW.state IN ('CALCULATED', 'REJECTED', 'PUBLICATION_PENDING') THEN
        RETURN NEW;
    END IF;
    IF OLD.state = 'PUBLICATION_PENDING' AND NEW.state IN ('APPLIED', 'FAILED')
        AND (NEW.generation_id, NEW.prices::text, NEW.decided_at)
            IS NOT DISTINCT FROM (OLD.generation_id, OLD.prices::text, OLD.decided_at) THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'an instruction is decided once and settled once';
END $$;

-- The row that orders the instructions of a profile and event: who is in flight, and which markets the last published
-- calculation covered, so that a later one does not take markets down by leaving them out.
CREATE TABLE trading_event_control (
    tenant_id             uuid NOT NULL,
    book_id               uuid NOT NULL,
    profile_id            uuid NOT NULL,
    event_id              uuid NOT NULL,
    active_instruction_id uuid REFERENCES trading_instruction (id),
    members               json NOT NULL,
    PRIMARY KEY (tenant_id, book_id, profile_id, event_id)
);

GRANT SELECT, INSERT, UPDATE ON trading_event_control TO trading_operations_app;
GRANT SELECT ON trading_event_control TO trading_operations_backup, trading_operations_ro;

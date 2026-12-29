-- S14: a closed state, which is final, and the history of every change of an offer.
ALTER TABLE market_offer DROP CONSTRAINT market_offer_state_check;
ALTER TABLE market_offer ADD CONSTRAINT market_offer_state_check CHECK (state IN ('OPEN', 'SUSPENDED', 'CLOSED'));

CREATE TABLE offer_change (
    tenant_id   uuid        NOT NULL,
    book_id     uuid        NOT NULL,
    profile_id  uuid        NOT NULL,
    market_id   uuid        NOT NULL,
    revision    bigint      NOT NULL,
    state       text        NOT NULL,
    cause       text,
    version     bigint      NOT NULL,
    actor       text        NOT NULL,
    reason      text        NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id, profile_id, market_id, revision)
);

CREATE OR REPLACE FUNCTION publication_guard_offer() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.state = 'CLOSED' THEN
        RAISE EXCEPTION 'a closed market stays closed';
    END IF;
    IF NEW.version < OLD.version OR NEW.revision <> OLD.revision + 1 THEN
        RAISE EXCEPTION 'a published version never goes back and each change has the next revision';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER offer_change_keep BEFORE UPDATE OR DELETE ON offer_change
    FOR EACH ROW EXECUTE FUNCTION publication_refuse_change();

GRANT SELECT, INSERT ON offer_change TO market_publication_app;
GRANT SELECT ON offer_change TO market_publication_backup, market_publication_ro;

-- S14: immutable published snapshots and the offer of each market in a profile. A published version never goes
-- back and every change of an offer has its own revision.
CREATE TABLE publication (
    tenant_id     uuid        NOT NULL,
    book_id       uuid        NOT NULL,
    profile_id    uuid        NOT NULL,
    market_id     uuid        NOT NULL,
    version       bigint      NOT NULL,
    event_id      uuid        NOT NULL,
    generation_id uuid        NOT NULL,
    board_revision bigint     NOT NULL,
    content       json        NOT NULL,
    actor         text        NOT NULL,
    reason        text        NOT NULL,
    recorded_at   timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id, profile_id, market_id, version)
);

CREATE TABLE market_offer (
    tenant_id   uuid        NOT NULL,
    book_id     uuid        NOT NULL,
    profile_id  uuid        NOT NULL,
    market_id   uuid        NOT NULL,
    state       text        NOT NULL CHECK (state IN ('OPEN', 'SUSPENDED')),
    cause       text,
    version     bigint      NOT NULL,
    revision    bigint      NOT NULL,
    board_revision bigint   NOT NULL,
    valid_until timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, book_id, profile_id, market_id),
    FOREIGN KEY (tenant_id, book_id, profile_id, market_id, version) REFERENCES publication,
    CONSTRAINT market_offer_cause CHECK ((state = 'OPEN') = (cause IS NULL))
);

CREATE FUNCTION publication_guard_offer() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.version < OLD.version OR NEW.revision <> OLD.revision + 1 THEN
        RAISE EXCEPTION 'a published version never goes back and each change has the next revision';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER market_offer_guard BEFORE UPDATE ON market_offer
    FOR EACH ROW EXECUTE FUNCTION publication_guard_offer();
CREATE TRIGGER market_offer_keep BEFORE DELETE ON market_offer
    FOR EACH ROW EXECUTE FUNCTION publication_refuse_change();
CREATE TRIGGER publication_keep BEFORE UPDATE OR DELETE ON publication
    FOR EACH ROW EXECUTE FUNCTION publication_refuse_change();

GRANT SELECT, INSERT ON publication, market_offer TO market_publication_app;
GRANT UPDATE (state, cause, version, revision, board_revision, valid_until) ON market_offer TO market_publication_app;
GRANT SELECT ON publication, market_offer TO market_publication_backup, market_publication_ro;

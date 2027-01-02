-- S14: the publication fence of a book as S01 states it (F012-02). It only moves forward: a later epoch or version,
-- or the same one from open to blocked. When it was confirmed is held in memory and never stored.
CREATE TABLE book_fence (
    tenant_id  uuid        NOT NULL,
    book_id    uuid        NOT NULL,
    epoch      bigint      NOT NULL CHECK (epoch > 0),
    version    bigint      NOT NULL CHECK (version > 0),
    state      text        NOT NULL CHECK (state IN ('OPEN', 'BLOCKED')),
    changed_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id)
);

CREATE FUNCTION publication_guard_fence() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (NEW.epoch, NEW.version) < (OLD.epoch, OLD.version)
        OR ((NEW.epoch, NEW.version) = (OLD.epoch, OLD.version) AND OLD.state = 'BLOCKED' AND NEW.state <> 'BLOCKED')
    THEN
        RAISE EXCEPTION 'the fence of book % only moves forward', OLD.book_id;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER book_fence_guard BEFORE UPDATE ON book_fence
    FOR EACH ROW EXECUTE FUNCTION publication_guard_fence();
CREATE TRIGGER book_fence_keep BEFORE DELETE ON book_fence
    FOR EACH ROW EXECUTE FUNCTION publication_refuse_change();

GRANT SELECT, INSERT ON book_fence TO market_publication_app;
GRANT UPDATE (epoch, version, state, changed_at) ON book_fence TO market_publication_app;
GRANT SELECT ON book_fence TO market_publication_backup, market_publication_ro;

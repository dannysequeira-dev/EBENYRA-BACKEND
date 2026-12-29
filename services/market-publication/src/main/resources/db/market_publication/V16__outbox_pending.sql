-- S14: the facts that still have to be sent, so that the relay does not search the history (ADR-028). The fact
-- history is not changed. A marker is written with its fact and goes with the record of its delivery or exclusion,
-- each in the transaction of that write. It is bookkeeping and holds no decision.
CREATE TABLE outbox_pending (
    sequence bigint PRIMARY KEY,
    event_id uuid   NOT NULL UNIQUE REFERENCES outbox_event
);

CREATE FUNCTION outbox_mark_pending() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO outbox_pending (sequence, event_id) VALUES (NEW.sequence, NEW.event_id);
    RETURN NULL;
END $$;

CREATE FUNCTION outbox_clear_pending() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM outbox_pending WHERE event_id = NEW.event_id;
    RETURN NULL;
END $$;

-- Creating a trigger waits for open writers and holds back new ones until this migration commits, so that no fact
-- falls between the triggers and the rows filled in below.
CREATE TRIGGER outbox_event_pending AFTER INSERT ON outbox_event
    FOR EACH ROW EXECUTE FUNCTION outbox_mark_pending();
CREATE TRIGGER outbox_delivery_clears AFTER INSERT ON outbox_delivery
    FOR EACH ROW EXECUTE FUNCTION outbox_clear_pending();
CREATE TRIGGER outbox_exclusion_clears AFTER INSERT ON outbox_exclusion
    FOR EACH ROW EXECUTE FUNCTION outbox_clear_pending();

INSERT INTO outbox_pending (sequence, event_id)
SELECT o.sequence, o.event_id FROM outbox_event o
WHERE NOT EXISTS (SELECT 1 FROM outbox_delivery d WHERE d.event_id = o.event_id)
    AND NOT EXISTS (SELECT 1 FROM outbox_exclusion x WHERE x.event_id = o.event_id);

GRANT SELECT, INSERT, DELETE ON outbox_pending TO market_publication_app;
GRANT SELECT ON outbox_pending TO market_publication_backup, market_publication_ro;

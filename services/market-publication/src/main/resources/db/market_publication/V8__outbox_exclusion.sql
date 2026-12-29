-- S14: facts that are never to be relayed are recorded apart from delivered ones (ADR-028, cutover). V7 had marked
-- offer facts without selections as delivered although nothing had been sent; those marks move here.
CREATE TABLE outbox_exclusion (
    event_id    uuid        PRIMARY KEY REFERENCES outbox_event,
    reason      text        NOT NULL,
    cutover     text        NOT NULL,
    excluded_at timestamptz NOT NULL DEFAULT now()
);

-- Only a migration excludes a fact; the running service can read the decision and no more.
GRANT SELECT ON outbox_exclusion TO market_publication_app, market_publication_backup, market_publication_ro;

INSERT INTO outbox_exclusion (event_id, reason, cutover)
    SELECT event_id, 'OFFER_WITHOUT_SELECTIONS', 'S14-V8' FROM outbox_event
    WHERE event_type LIKE 'Market%' AND NOT (payload ? 'selections');

DELETE FROM outbox_delivery WHERE event_id IN (SELECT event_id FROM outbox_exclusion);

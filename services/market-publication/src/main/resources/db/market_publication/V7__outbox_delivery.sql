-- S14: which facts the relay has delivered (ADR-028). The facts themselves stay as they are.
CREATE TABLE outbox_delivery (
    event_id     uuid        PRIMARY KEY REFERENCES outbox_event,
    delivered_at timestamptz NOT NULL DEFAULT now()
);

-- Offer facts written before they stated their market revision and selections are not relayed.
INSERT INTO outbox_delivery (event_id)
    SELECT event_id FROM outbox_event WHERE event_type LIKE 'Market%' AND NOT (payload ? 'selections');

GRANT SELECT, INSERT ON outbox_delivery TO market_publication_app;
GRANT SELECT ON outbox_delivery TO market_publication_backup, market_publication_ro;

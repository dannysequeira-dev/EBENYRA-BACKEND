-- S10: which facts the relay has delivered, and which are never to be relayed (ADR-028). The facts stay as they are.
CREATE TABLE outbox_delivery (
    event_id     uuid        PRIMARY KEY REFERENCES outbox_event,
    delivered_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE outbox_exclusion (
    event_id    uuid        PRIMARY KEY REFERENCES outbox_event,
    reason      text        NOT NULL,
    cutover     text        NOT NULL,
    excluded_at timestamptz NOT NULL DEFAULT now()
);

-- The earlier selection facts name their market as aggregate (V2); a consumer starts from this service's own state.
INSERT INTO outbox_exclusion (event_id, reason, cutover)
SELECT event_id, 'LEGACY_SELECTION_IDENTITY', 'V3' FROM outbox_event
WHERE event_type = 'SelectionDefined' AND aggregate_type = 'Market';

GRANT SELECT, INSERT ON outbox_delivery TO market_catalog_app;
-- Only a migration excludes a fact; the running service can read the decision and no more.
GRANT SELECT ON outbox_exclusion TO market_catalog_app;
GRANT SELECT ON outbox_delivery, outbox_exclusion TO market_catalog_backup, market_catalog_ro;

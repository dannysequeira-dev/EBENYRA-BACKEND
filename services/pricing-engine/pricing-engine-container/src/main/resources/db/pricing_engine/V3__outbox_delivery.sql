-- S12: which facts the relay has delivered, and which are never to be relayed (ADR-028). S12 excludes none.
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

GRANT SELECT, INSERT ON outbox_delivery TO pricing_engine_app;
-- Only a migration excludes a fact; the running service can read the decision and no more.
GRANT SELECT ON outbox_exclusion TO pricing_engine_app;
GRANT SELECT ON outbox_delivery, outbox_exclusion TO pricing_engine_backup, pricing_engine_ro;

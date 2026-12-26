-- Which invalidating facts the publication service has acknowledged (ADR-028).
CREATE TABLE outbox_invalidation (
    event_id        uuid        PRIMARY KEY REFERENCES outbox_event,
    acknowledged_at timestamptz NOT NULL DEFAULT now()
);

GRANT SELECT, INSERT ON outbox_invalidation TO pricing_engine_app;
GRANT SELECT ON outbox_invalidation TO pricing_engine_backup, pricing_engine_ro;

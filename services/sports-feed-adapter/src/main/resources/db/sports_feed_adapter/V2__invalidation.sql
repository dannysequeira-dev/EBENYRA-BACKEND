-- Which invalidating facts the publication service has acknowledged (ADR-028).
CREATE TABLE outbox_invalidation (
    event_id        uuid        PRIMARY KEY REFERENCES outbox_event,
    acknowledged_at timestamptz NOT NULL DEFAULT now()
);

GRANT SELECT, INSERT ON outbox_invalidation TO sports_feed_adapter_app;
GRANT SELECT ON outbox_invalidation TO sports_feed_adapter_backup, sports_feed_adapter_ro;

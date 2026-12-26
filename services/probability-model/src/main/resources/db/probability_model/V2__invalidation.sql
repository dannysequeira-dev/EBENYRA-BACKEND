-- Which invalidating facts the publication service has acknowledged (ADR-028).
CREATE TABLE outbox_invalidation (
    event_id        uuid        PRIMARY KEY REFERENCES outbox_event,
    acknowledged_at timestamptz NOT NULL DEFAULT now()
);

GRANT SELECT, INSERT ON outbox_invalidation TO probability_model_app;
GRANT SELECT ON outbox_invalidation TO probability_model_backup, probability_model_ro;

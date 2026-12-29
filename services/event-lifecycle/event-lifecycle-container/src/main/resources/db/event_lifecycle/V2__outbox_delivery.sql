-- S07: which facts the relay has delivered (ADR-028). The facts themselves stay as they are.
CREATE TABLE outbox_delivery (
    event_id     uuid        PRIMARY KEY REFERENCES outbox_event,
    delivered_at timestamptz NOT NULL DEFAULT now()
);

GRANT SELECT, INSERT ON outbox_delivery TO event_lifecycle_app;
GRANT SELECT ON outbox_delivery TO event_lifecycle_backup, event_lifecycle_ro;

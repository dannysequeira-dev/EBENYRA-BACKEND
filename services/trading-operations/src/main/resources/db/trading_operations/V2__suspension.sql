-- S13: whether a trader holds a market of a profile suspended. Who changed it and why is in the facts, which are kept.
-- The second table records which of them the publication service has acknowledged (ADR-028).
CREATE TABLE trading_suspension (
    tenant_id  uuid    NOT NULL,
    book_id    uuid    NOT NULL,
    profile_id uuid    NOT NULL,
    market_id  uuid    NOT NULL,
    version    bigint  NOT NULL,
    suspended  boolean NOT NULL,
    PRIMARY KEY (tenant_id, book_id, profile_id, market_id)
);
CREATE TABLE outbox_invalidation (
    event_id        uuid        PRIMARY KEY REFERENCES outbox_event,
    acknowledged_at timestamptz NOT NULL DEFAULT now()
);

GRANT SELECT, INSERT ON trading_suspension, outbox_invalidation TO trading_operations_app;
GRANT UPDATE (version, suspended) ON trading_suspension TO trading_operations_app;
GRANT SELECT ON trading_suspension, outbox_invalidation TO trading_operations_backup, trading_operations_ro;

-- S07: facts that are never to be relayed are recorded apart from delivered ones (ADR-028). S07 excludes none.
CREATE TABLE outbox_exclusion (
    event_id    uuid        PRIMARY KEY REFERENCES outbox_event,
    reason      text        NOT NULL,
    cutover     text        NOT NULL,
    excluded_at timestamptz NOT NULL DEFAULT now()
);

-- Only a migration excludes a fact; the running service can read the decision and no more.
GRANT SELECT ON outbox_exclusion TO event_lifecycle_app, event_lifecycle_backup, event_lifecycle_ro;

-- S14: what owners stated that offers may not depend on, so that later commands are refused too (ADR-028).
CREATE TABLE invalidation (
    tenant_id      uuid        NOT NULL,
    book_id        uuid        NOT NULL,
    event_id       uuid        NOT NULL,
    kind           text        NOT NULL,
    model_id       text,
    model_version  integer,
    policy_version bigint,
    effective_at   timestamptz NOT NULL,
    received_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id, event_id)
);

GRANT SELECT, INSERT ON invalidation TO market_publication_app;
GRANT SELECT ON invalidation TO market_publication_backup, market_publication_ro;

-- S14: records that its consumer could not apply (ADR-028). Evidence, so never changed or removed.
CREATE TABLE fact_quarantine (
    consumer       text        NOT NULL,
    topic_id       text        NOT NULL,
    partition_no   integer     NOT NULL,
    offset_no      bigint      NOT NULL,
    event_id       text,
    scope          text        NOT NULL CHECK (scope IN ('EVENT', 'CONSUMER')),
    reason         text        NOT NULL,
    record         bytea       NOT NULL,
    quarantined_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, topic_id, partition_no, offset_no)
);

GRANT SELECT, INSERT ON fact_quarantine TO market_publication_app;
GRANT SELECT ON fact_quarantine TO market_publication_backup, market_publication_ro;

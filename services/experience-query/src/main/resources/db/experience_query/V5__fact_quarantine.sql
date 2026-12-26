-- S35: records that its consumer could not apply (ADR-028). Evidence, so never changed or removed.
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

GRANT SELECT, INSERT ON fact_quarantine TO experience_query_app;
GRANT SELECT ON fact_quarantine TO experience_query_backup, experience_query_ro;

-- A block is a phase of its own: unlike an unfinished rebuild, only an asked recovery ends it.
ALTER TABLE projection_state DROP CONSTRAINT projection_state_phase_check;
ALTER TABLE projection_state ADD CONSTRAINT projection_state_phase_check
    CHECK (phase IN ('REBUILDING', 'ACTIVE', 'BLOCKED'));

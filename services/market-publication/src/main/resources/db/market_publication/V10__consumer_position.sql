-- S14: where its consumer stands in the log (ADR-028). Forgetting a position makes it recover from the owner.
CREATE TABLE consumer_position (
    consumer     text    NOT NULL,
    partition_no integer NOT NULL,
    topic_id     text    NOT NULL,
    next_offset  bigint  NOT NULL,
    leader_epoch integer,
    PRIMARY KEY (consumer, partition_no)
);

GRANT SELECT, INSERT, UPDATE, DELETE ON consumer_position TO market_publication_app;
GRANT SELECT ON consumer_position TO market_publication_backup, market_publication_ro;

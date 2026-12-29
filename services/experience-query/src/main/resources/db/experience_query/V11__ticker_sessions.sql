-- S35: a session is for players or for staff; and the epoch and retention of each book's ticker.
ALTER TABLE realtime_session ADD COLUMN audience text NOT NULL DEFAULT 'PLAYER'
    CHECK (audience IN ('PLAYER', 'STAFF'));

CREATE TABLE ticker_stream (
    tenant_id      uuid   NOT NULL,
    book_id        uuid   NOT NULL,
    epoch          bigint NOT NULL,
    pruned_through bigint NOT NULL,
    PRIMARY KEY (tenant_id, book_id)
);

GRANT SELECT, INSERT, UPDATE ON ticker_stream TO experience_query_app;
GRANT SELECT ON ticker_stream TO experience_query_backup, experience_query_ro;

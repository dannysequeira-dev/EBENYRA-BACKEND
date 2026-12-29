-- S35: the ordered log of visible changes of each book, which live clients read from their position. An entry names the
-- event only: what it shows is read when the entry is read. The epoch ends every position taken before it.
CREATE TABLE stream_head (
    tenant_id     uuid        NOT NULL,
    book_id       uuid        NOT NULL,
    epoch         uuid        NOT NULL,
    last_sequence bigint      NOT NULL CHECK (last_sequence >= 0),
    swept_until   timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id)
);

CREATE TABLE stream_entry (
    tenant_id   uuid    NOT NULL,
    book_id     uuid    NOT NULL,
    sequence    bigint  NOT NULL,
    event_id    uuid    NOT NULL,
    -- Whether the event could be seen before the change, so that a removal is told only about what was shown.
    was_visible boolean NOT NULL,
    PRIMARY KEY (tenant_id, book_id, sequence)
);

GRANT SELECT, INSERT, UPDATE ON stream_head TO experience_query_app;
GRANT SELECT, INSERT, DELETE ON stream_entry TO experience_query_app;
GRANT SELECT ON stream_head, stream_entry TO experience_query_backup, experience_query_ro;

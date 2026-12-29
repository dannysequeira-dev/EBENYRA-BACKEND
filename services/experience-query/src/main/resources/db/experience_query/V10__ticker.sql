-- S35: the staff odds ticker (specs/011-odds-pricing-realtime/contracts/staff-ticker.md). Actor and reason are kept
-- here only; no player query reads these tables.
CREATE TABLE ticker_entry (
    sequence  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id uuid NOT NULL,
    book_id   uuid NOT NULL,
    kind      text NOT NULL,
    content   json NOT NULL
);
CREATE INDEX ticker_entry_book ON ticker_entry (tenant_id, book_id, sequence);

CREATE TABLE ticker_published (
    tenant_id  uuid NOT NULL,
    book_id    uuid NOT NULL,
    profile_id uuid NOT NULL,
    market_id  uuid NOT NULL,
    content    json NOT NULL,
    PRIMARY KEY (tenant_id, book_id, profile_id, market_id)
);

CREATE TABLE ticker_taken (
    tenant_id      uuid NOT NULL,
    book_id        uuid NOT NULL,
    instruction_id uuid NOT NULL,
    state          text NOT NULL,
    PRIMARY KEY (tenant_id, book_id, instruction_id, state)
);

CREATE TABLE ticker_origin (
    tenant_id     uuid NOT NULL,
    book_id       uuid NOT NULL,
    generation_id uuid NOT NULL,
    content       json NOT NULL,
    PRIMARY KEY (tenant_id, book_id, generation_id)
);

CREATE TABLE ticker_awaiting (
    tenant_id     uuid   NOT NULL,
    book_id       uuid   NOT NULL,
    generation_id uuid   NOT NULL,
    sequence      bigint NOT NULL,
    event_id      uuid,
    profile_id    uuid   NOT NULL,
    market_id     uuid   NOT NULL,
    PRIMARY KEY (tenant_id, book_id, generation_id, sequence)
);

CREATE TABLE ticker_position (
    tenant_id    uuid        NOT NULL,
    book_id      uuid        NOT NULL,
    read_from    timestamptz NOT NULL,
    succeeded_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, book_id)
);

GRANT SELECT, INSERT, UPDATE, DELETE ON ticker_entry, ticker_published, ticker_taken, ticker_origin, ticker_awaiting,
    ticker_position TO experience_query_app;
GRANT SELECT ON ticker_entry, ticker_published, ticker_taken, ticker_origin, ticker_awaiting, ticker_position
    TO experience_query_backup, experience_query_ro;
GRANT SELECT ON SEQUENCE ticker_entry_sequence_seq TO experience_query_backup;

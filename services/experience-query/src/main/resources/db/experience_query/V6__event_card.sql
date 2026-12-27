-- S35: what S07 states about each event of the board, and the S06 names it pins. Copies that can be read again.
CREATE TABLE event_card (
    tenant_id            uuid        NOT NULL,
    book_id              uuid        NOT NULL,
    event_id             uuid        NOT NULL,
    revision             integer     NOT NULL,
    sport_id             uuid        NOT NULL,
    sport_revision       integer     NOT NULL,
    competition_id       uuid,
    competition_revision integer,
    season_id            uuid,
    season_revision      integer,
    scheduled_start      timestamptz,
    participants         json        NOT NULL,
    PRIMARY KEY (tenant_id, book_id, event_id)
);

CREATE TABLE catalog_name (
    tenant_id uuid    NOT NULL,
    entry_id  uuid    NOT NULL,
    revision  integer NOT NULL,
    kind      text    NOT NULL CHECK (kind IN ('SPORT', 'COMPETITION', 'SEASON', 'PARTICIPANT')),
    name      text    NOT NULL CHECK (length(name) BETWEEN 1 AND 200),
    PRIMARY KEY (tenant_id, entry_id, revision)
);

GRANT SELECT, INSERT, UPDATE, DELETE ON event_card TO experience_query_app;
GRANT SELECT, INSERT, DELETE ON catalog_name TO experience_query_app;
GRANT SELECT ON event_card, catalog_name TO experience_query_backup, experience_query_ro;

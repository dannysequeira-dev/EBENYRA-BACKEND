-- S14: the highest revision of each event that its owner has stated in a fact, kept also for an event with no board.
-- A fact and a command both lock this row before the board, so that a command cannot save an older owner read over a
-- withdrawal that arrived meanwhile.
CREATE TABLE owner_statement (
    tenant_id uuid    NOT NULL,
    event_id  uuid    NOT NULL,
    revision  integer NOT NULL,
    PRIMARY KEY (tenant_id, event_id)
);

GRANT SELECT, INSERT, UPDATE (revision) ON owner_statement TO market_publication_app;
GRANT SELECT ON owner_statement TO market_publication_backup, market_publication_ro;

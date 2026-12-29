-- S14: the main line of a family as last published for a profile, as trading stated it with that publication.
CREATE TABLE main_line (
    tenant_id        uuid   NOT NULL,
    book_id          uuid   NOT NULL,
    profile_id       uuid   NOT NULL,
    event_id         uuid   NOT NULL,
    family_id        text   NOT NULL,
    main_market_id   uuid   NOT NULL,
    pointer_revision bigint NOT NULL CHECK (pointer_revision > 0),
    members          json   NOT NULL,
    revision         bigint NOT NULL CHECK (revision > 0),
    PRIMARY KEY (tenant_id, book_id, profile_id, event_id, family_id)
);

CREATE INDEX main_line_event ON main_line (tenant_id, book_id, event_id);

GRANT SELECT, INSERT, UPDATE ON main_line TO market_publication_app;
GRANT SELECT ON main_line TO market_publication_backup, market_publication_ro;

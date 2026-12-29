-- S35: the main line of a family for a profile, as S14 states it. A copy that a rebuild reads again.
CREATE TABLE main_line (
    tenant_id        uuid   NOT NULL,
    book_id          uuid   NOT NULL,
    profile_id       uuid   NOT NULL,
    event_id         uuid   NOT NULL,
    family_id        text   NOT NULL,
    main_market_id   uuid   NOT NULL,
    pointer_revision bigint NOT NULL,
    members          json   NOT NULL,
    revision         bigint NOT NULL,
    PRIMARY KEY (tenant_id, book_id, profile_id, event_id, family_id)
);

CREATE INDEX main_line_event ON main_line (tenant_id, book_id, event_id);

GRANT SELECT, INSERT, UPDATE, DELETE ON main_line TO experience_query_app;
GRANT SELECT ON main_line TO experience_query_backup, experience_query_ro;

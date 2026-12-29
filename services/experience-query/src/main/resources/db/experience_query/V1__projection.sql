-- S35: the views built from the facts of S14. Nothing here is canonical; every row carries the revision that guards it.
CREATE TABLE board (
    tenant_id       uuid        NOT NULL,
    book_id         uuid        NOT NULL,
    event_id        uuid        NOT NULL,
    revision        bigint      NOT NULL,
    intent          text        NOT NULL,
    sporting_status text        NOT NULL,
    owner_revision  integer     NOT NULL,
    authority_until timestamptz,
    PRIMARY KEY (tenant_id, book_id, event_id)
);

-- Kept apart from the board, because a renewal can arrive before the board revision it extends.
CREATE TABLE board_authority (
    tenant_id       uuid        NOT NULL,
    book_id         uuid        NOT NULL,
    event_id        uuid        NOT NULL,
    board_revision  bigint      NOT NULL,
    authority_until timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, book_id, event_id)
);

CREATE TABLE offer (
    tenant_id       uuid        NOT NULL,
    book_id         uuid        NOT NULL,
    profile_id      uuid        NOT NULL,
    market_id       uuid        NOT NULL,
    event_id        uuid        NOT NULL,
    revision        bigint      NOT NULL,
    state           text        NOT NULL,
    board_revision  bigint      NOT NULL,
    generation_id   uuid        NOT NULL,
    price_version   bigint      NOT NULL,
    market_revision bigint      NOT NULL,
    valid_until     timestamptz NOT NULL,
    selections      json        NOT NULL,
    PRIMARY KEY (tenant_id, book_id, profile_id, market_id)
);

CREATE INDEX offer_event ON offer (tenant_id, book_id, event_id);

CREATE TABLE distrusted_event (
    tenant_id  uuid        NOT NULL,
    book_id    uuid        NOT NULL,
    event_id   uuid        NOT NULL,
    detected_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id, event_id)
);

GRANT SELECT, INSERT, UPDATE ON board, board_authority, offer TO experience_query_app;
GRANT SELECT, INSERT ON distrusted_event TO experience_query_app;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO experience_query_backup, experience_query_ro;

-- S14: the latest price version that the pricing owner stated for a market of a profile, and whether it contradicted
-- itself, so that a command whose read is older is refused (ADR-028).
CREATE TABLE price_statement (
    tenant_id  uuid    NOT NULL,
    book_id    uuid    NOT NULL,
    profile_id uuid    NOT NULL,
    market_id  uuid    NOT NULL,
    version    bigint  NOT NULL,
    contradicted boolean NOT NULL,
    PRIMARY KEY (tenant_id, book_id, profile_id, market_id)
);

GRANT SELECT, INSERT, UPDATE ON price_statement TO market_publication_app;
GRANT SELECT ON price_statement TO market_publication_backup, market_publication_ro;

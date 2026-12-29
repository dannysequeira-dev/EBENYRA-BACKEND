-- S14: the latest hold that trading stated for a market of a profile, so that later commands are refused (ADR-028).
CREATE TABLE trading_suspension (
    tenant_id  uuid    NOT NULL,
    book_id    uuid    NOT NULL,
    profile_id uuid    NOT NULL,
    market_id  uuid    NOT NULL,
    version    bigint  NOT NULL,
    suspended  boolean NOT NULL,
    PRIMARY KEY (tenant_id, book_id, profile_id, market_id)
);

GRANT SELECT, INSERT, UPDATE ON trading_suspension TO market_publication_app;
GRANT SELECT ON trading_suspension TO market_publication_backup, market_publication_ro;

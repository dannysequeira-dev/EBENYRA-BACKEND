-- S14: the latest revision that the market owner stated, so that a command whose read is older is refused (ADR-028).
CREATE TABLE market_statement (
    tenant_id uuid    NOT NULL,
    market_id uuid    NOT NULL,
    revision  integer NOT NULL,
    PRIMARY KEY (tenant_id, market_id)
);

GRANT SELECT, INSERT, UPDATE ON market_statement TO market_publication_app;
GRANT SELECT ON market_statement TO market_publication_backup, market_publication_ro;

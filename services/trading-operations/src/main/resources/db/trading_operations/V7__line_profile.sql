-- S13: the pricing profiles of a book. Append-only; the newest version counts.
CREATE TABLE trading_line_profile (
    tenant_id   uuid        NOT NULL,
    book_id     uuid        NOT NULL,
    profile_id  uuid        NOT NULL,
    version     bigint      NOT NULL CHECK (version > 0),
    kind        text        NOT NULL CHECK (kind IN ('MAIN', 'ALTERNATE')),
    name        text        NOT NULL,
    active      boolean     NOT NULL,
    actor       text        NOT NULL,
    reason      text        NOT NULL,
    recorded_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, book_id, profile_id, version),
    CONSTRAINT trading_line_profile_main CHECK (kind <> 'MAIN' OR active)
);

-- A MAIN profile is never retired and keeps its kind, so its first version says that a book has one.
CREATE UNIQUE INDEX trading_line_profile_one_main ON trading_line_profile (tenant_id, book_id)
    WHERE kind = 'MAIN' AND version = 1;

CREATE TRIGGER trading_line_profile_keep BEFORE UPDATE OR DELETE ON trading_line_profile
    FOR EACH ROW EXECUTE FUNCTION trading_refuse_change();
CREATE TRIGGER trading_line_profile_no_truncate BEFORE TRUNCATE ON trading_line_profile
    FOR EACH STATEMENT EXECUTE FUNCTION trading_refuse_change();

GRANT SELECT, INSERT ON trading_line_profile TO trading_operations_app;
GRANT SELECT ON trading_line_profile TO trading_operations_backup, trading_operations_ro;

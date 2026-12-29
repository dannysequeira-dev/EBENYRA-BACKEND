-- S13: which market is the main line of a family, for a profile and event. Append-only; the highest revision is current.
CREATE TABLE trading_main_line (
    tenant_id      uuid        NOT NULL,
    book_id        uuid        NOT NULL,
    profile_id     uuid        NOT NULL,
    event_id       uuid        NOT NULL,
    family_id      text        NOT NULL,
    revision       bigint      NOT NULL CHECK (revision > 0),
    market_id      uuid        NOT NULL,
    instruction_id uuid        NOT NULL REFERENCES trading_instruction (id),
    recorded_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id, profile_id, event_id, family_id, revision)
);

CREATE TRIGGER trading_main_line_keep BEFORE UPDATE OR DELETE ON trading_main_line
    FOR EACH ROW EXECUTE FUNCTION trading_refuse_change();
CREATE TRIGGER trading_main_line_no_truncate BEFORE TRUNCATE ON trading_main_line
    FOR EACH STATEMENT EXECUTE FUNCTION trading_refuse_change();

GRANT SELECT, INSERT ON trading_main_line TO trading_operations_app;
GRANT SELECT ON trading_main_line TO trading_operations_backup, trading_operations_ro;

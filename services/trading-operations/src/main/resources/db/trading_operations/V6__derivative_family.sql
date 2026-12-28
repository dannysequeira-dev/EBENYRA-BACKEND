-- S13: the configuration of the alternate lines of a family. Append-only; the newest version counts.
CREATE TABLE trading_family_config (
    tenant_id   uuid        NOT NULL,
    book_id     uuid        NOT NULL,
    profile_id  uuid        NOT NULL,
    event_id    uuid        NOT NULL,
    template_id uuid        NOT NULL,
    period_code text        NOT NULL,
    conditions  text        NOT NULL,
    version     bigint      NOT NULL CHECK (version > 0),
    enabled     boolean     NOT NULL,
    lines_above integer     NOT NULL CHECK (lines_above >= 0),
    lines_below integer     NOT NULL CHECK (lines_below >= 0),
    increment   text        NOT NULL,
    min_line    text,
    max_line    text,
    model_id    uuid,
    actor       text        NOT NULL,
    reason      text        NOT NULL,
    recorded_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, book_id, profile_id, event_id, template_id, period_code, conditions, version),
    CONSTRAINT trading_family_config_size CHECK (lines_above + lines_below <= 49),
    CONSTRAINT trading_family_config_model CHECK (NOT enabled OR model_id IS NOT NULL)
);

CREATE TRIGGER trading_family_config_keep BEFORE UPDATE OR DELETE ON trading_family_config
    FOR EACH ROW EXECUTE FUNCTION trading_refuse_change();
CREATE TRIGGER trading_family_config_no_truncate BEFORE TRUNCATE ON trading_family_config
    FOR EACH STATEMENT EXECUTE FUNCTION trading_refuse_change();

GRANT SELECT, INSERT ON trading_family_config TO trading_operations_app;
GRANT SELECT ON trading_family_config TO trading_operations_backup, trading_operations_ro;

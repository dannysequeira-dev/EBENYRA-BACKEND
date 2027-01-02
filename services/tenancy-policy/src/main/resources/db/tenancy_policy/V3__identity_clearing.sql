-- C3 clarification 16 and ADR-032 point 5: the alarm of the identity witness ends by a declared recovery (a higher
-- epoch) or by a statement of both authority keys that is bound to what was witnessed and used once.
CREATE TABLE identity_witness_clearing (
    statement_id uuid        PRIMARY KEY,
    epoch        bigint      NOT NULL,
    number       bigint      NOT NULL,
    digest       text        NOT NULL,
    used_at      timestamptz NOT NULL DEFAULT now()
);
CREATE TRIGGER identity_witness_clearing_frozen BEFORE UPDATE OR DELETE ON identity_witness_clearing
    FOR EACH ROW EXECUTE FUNCTION tenancy_refuse();
GRANT SELECT, INSERT ON identity_witness_clearing TO tenancy_policy_app;
GRANT SELECT ON identity_witness_clearing TO tenancy_policy_backup, tenancy_policy_ro;

CREATE OR REPLACE FUNCTION tenancy_guard_witness() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.flagged_at IS NOT NULL AND NEW.flagged_at IS DISTINCT FROM OLD.flagged_at
        AND (NEW.flagged_at IS NOT NULL OR NOT (
            NEW.epoch > OLD.epoch
            OR EXISTS (SELECT 1 FROM identity_witness_clearing c WHERE c.epoch = OLD.epoch
                AND c.number = OLD.number AND c.digest = OLD.digest AND c.used_at >= OLD.flagged_at))) THEN
        RAISE EXCEPTION 'the alarm of the identity witness stays';
    END IF;
    RETURN NEW;
END $$;

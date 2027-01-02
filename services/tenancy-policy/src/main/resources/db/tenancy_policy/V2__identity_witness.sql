-- C3: what S01 holds to witness S02 (ADR-032, T309). The last number and digest of the security chain of S02, and
-- copies of what a restore of S02 must not forget. Nothing here is ever deleted.
CREATE TABLE identity_witness (
    id             smallint PRIMARY KEY CHECK (id = 1),
    epoch          bigint   NOT NULL DEFAULT 0,
    number         bigint   NOT NULL DEFAULT 0,
    digest         text     NOT NULL DEFAULT '',
    strikes        integer  NOT NULL DEFAULT 0,
    flagged_at     timestamptz,
    facts_epoch    bigint   NOT NULL DEFAULT 0,
    facts_position bigint   NOT NULL DEFAULT 0
);
INSERT INTO identity_witness (id) VALUES (1);

CREATE TABLE staff_security_copy (
    epoch       bigint      NOT NULL,
    position    bigint      NOT NULL,
    subject_id  uuid        NOT NULL,
    type        text        NOT NULL,
    occurred_at timestamptz NOT NULL,
    PRIMARY KEY (epoch, position)
);

CREATE TABLE tenant_recovery_key_copy (
    tenant_id   uuid    NOT NULL,
    version     integer NOT NULL,
    public_key  text    NOT NULL,
    fingerprint text    NOT NULL,
    PRIMARY KEY (tenant_id, version)
);

CREATE TABLE tenant_mark_copy (
    tenant_id uuid        PRIMARY KEY,
    marked_at timestamptz NOT NULL
);

-- A flag is cleared by no statement of the runtime role (clarification 16: without keys in the image S01 refuses).
CREATE FUNCTION tenancy_guard_witness() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.flagged_at IS NOT NULL AND NEW.flagged_at IS DISTINCT FROM OLD.flagged_at THEN
        RAISE EXCEPTION 'the alarm of the identity witness stays';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER identity_witness_guard BEFORE UPDATE ON identity_witness
    FOR EACH ROW EXECUTE FUNCTION tenancy_guard_witness();
CREATE TRIGGER identity_witness_keep BEFORE DELETE ON identity_witness
    FOR EACH ROW EXECUTE FUNCTION tenancy_refuse();
CREATE TRIGGER staff_security_copy_frozen BEFORE UPDATE OR DELETE ON staff_security_copy
    FOR EACH ROW EXECUTE FUNCTION tenancy_refuse();
CREATE TRIGGER tenant_recovery_key_copy_frozen BEFORE UPDATE OR DELETE ON tenant_recovery_key_copy
    FOR EACH ROW EXECUTE FUNCTION tenancy_refuse();
CREATE TRIGGER tenant_mark_copy_frozen BEFORE UPDATE OR DELETE ON tenant_mark_copy
    FOR EACH ROW EXECUTE FUNCTION tenancy_refuse();

GRANT SELECT ON identity_witness TO tenancy_policy_app;
GRANT UPDATE (epoch, number, digest, strikes, flagged_at, facts_epoch, facts_position)
    ON identity_witness TO tenancy_policy_app;
GRANT SELECT, INSERT ON staff_security_copy, tenant_recovery_key_copy, tenant_mark_copy TO tenancy_policy_app;
GRANT SELECT ON identity_witness, staff_security_copy, tenant_recovery_key_copy, tenant_mark_copy
    TO tenancy_policy_backup, tenancy_policy_ro;

-- The copies that name a tenant are of the platform: no tenant context reads them (ADR-030).
DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['tenant_recovery_key_copy', 'tenant_mark_copy'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format($p$CREATE POLICY platform_only ON %I TO tenancy_policy_app
            USING (current_setting('ebenyra.tenant', true) = 'platform')
            WITH CHECK (current_setting('ebenyra.tenant', true) = 'platform')$p$, t);
        EXECUTE format(
            'CREATE POLICY full_read ON %I FOR SELECT TO tenancy_policy_backup, tenancy_policy_ro USING (true)', t);
    END LOOP;
END $$;

-- S13: who is behind a change, who is responsible for standing work, and why waiting work ended (Spec 012).
-- Only additions: an earlier image runs on this schema. Old rows keep null, which reads "no person known".
DO $$
DECLARE
    changed text;
BEGIN
    FOREACH changed IN ARRAY ARRAY['trading_instruction', 'trading_transition', 'trading_lock',
        'trading_follow_rule', 'trading_family_config', 'trading_line_profile'] LOOP
        EXECUTE format('ALTER TABLE %I ADD COLUMN originator_kind text, ADD COLUMN originator_ref text, '
            'ADD COLUMN decision_id uuid, ADD COLUMN grant_version bigint', changed);
    END LOOP;
END $$;

ALTER TABLE trading_instruction ADD COLUMN end_cause text CHECK (end_cause IN ('AUTHORITY_WAIT'));

-- The newest entry of a rule or family version counts. An entry without a person waits for takeover.
CREATE TABLE trading_responsibility (
    tenant_id   uuid        NOT NULL,
    book_id     uuid        NOT NULL,
    kind        text        NOT NULL CHECK (kind IN ('RULE', 'FAMILY')),
    profile_id  uuid        NOT NULL,
    event_id    uuid        NOT NULL,
    part        text        NOT NULL,
    version     bigint      NOT NULL CHECK (version > 0),
    sequence    bigint      NOT NULL CHECK (sequence > 0),
    person      text,
    decision_id uuid,
    cause       text,
    digest      text,
    reason      text        NOT NULL,
    recorded_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, book_id, kind, profile_id, event_id, part, version, sequence),
    CONSTRAINT trading_responsibility_entry CHECK ((person IS NULL) = (cause IS NOT NULL))
);

CREATE TABLE trading_suspension_history (
    tenant_id       uuid        NOT NULL,
    book_id         uuid        NOT NULL,
    profile_id      uuid        NOT NULL,
    market_id       uuid        NOT NULL,
    version         bigint      NOT NULL CHECK (version > 0),
    suspended       boolean     NOT NULL,
    actor           text        NOT NULL,
    reason          text        NOT NULL,
    originator_kind text,
    originator_ref  text,
    decision_id     uuid,
    grant_version   bigint,
    recorded_at     timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id, profile_id, market_id, version)
);

DO $$
DECLARE
    kept text;
BEGIN
    FOREACH kept IN ARRAY ARRAY['trading_responsibility', 'trading_suspension_history'] LOOP
        EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON %I FOR EACH ROW '
            'EXECUTE FUNCTION trading_refuse_change()', kept || '_keep', kept);
        EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON %I FOR EACH STATEMENT '
            'EXECUTE FUNCTION trading_refuse_change()', kept || '_no_truncate', kept);
        EXECUTE format('GRANT SELECT, INSERT ON %I TO trading_operations_app', kept);
        EXECUTE format('GRANT SELECT ON %I TO trading_operations_backup, trading_operations_ro', kept);
    END LOOP;
END $$;

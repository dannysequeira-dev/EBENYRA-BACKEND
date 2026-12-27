-- S13: manual locks and follow rules. Every table is append-only; the newest revision or version counts.
CREATE TABLE trading_lock (
    tenant_id    uuid        NOT NULL,
    book_id      uuid        NOT NULL,
    profile_id   uuid        NOT NULL,
    event_id     uuid        NOT NULL,
    market_id    uuid        NOT NULL,
    revision     bigint      NOT NULL CHECK (revision > 0),
    locked       boolean     NOT NULL,
    locked_until timestamptz,
    actor        text        NOT NULL,
    reason       text        NOT NULL,
    recorded_at  timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, book_id, profile_id, market_id, revision),
    CONSTRAINT trading_lock_expiry CHECK (locked = (locked_until IS NOT NULL))
);

CREATE TABLE trading_follow_rule (
    tenant_id         uuid        NOT NULL,
    book_id           uuid        NOT NULL,
    profile_id        uuid        NOT NULL,
    event_id          uuid        NOT NULL,
    version           bigint      NOT NULL CHECK (version > 0),
    active            boolean     NOT NULL,
    source_book_id    uuid,
    source_profile_id uuid,
    source_event_id   uuid,
    expires_at        timestamptz NOT NULL,
    content           json        NOT NULL,
    PRIMARY KEY (tenant_id, book_id, profile_id, event_id, version)
);

CREATE TABLE trading_follow_instruction (
    instruction_id uuid   PRIMARY KEY REFERENCES trading_instruction (id),
    sequence       bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
    tenant_id      uuid   NOT NULL,
    book_id        uuid   NOT NULL,
    profile_id     uuid   NOT NULL,
    event_id       uuid   NOT NULL,
    content        json   NOT NULL
);
CREATE INDEX trading_follow_instruction_target
    ON trading_follow_instruction (tenant_id, book_id, profile_id, event_id, sequence);

CREATE TABLE trading_follow_skip (
    tenant_id    uuid        NOT NULL,
    book_id      uuid        NOT NULL,
    profile_id   uuid        NOT NULL,
    event_id     uuid        NOT NULL,
    rule_version bigint      NOT NULL,
    inputs       text        NOT NULL,
    code         text        NOT NULL,
    recorded_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id, profile_id, event_id, rule_version, inputs, code)
);

-- Written before the publication owner is first asked; from then on the outcome is the owner's to give.
CREATE TABLE trading_publication_sent (
    instruction_id uuid        PRIMARY KEY REFERENCES trading_instruction (id),
    sent_at        timestamptz NOT NULL DEFAULT now()
);

DO $$
DECLARE
    kept text;
BEGIN
    FOREACH kept IN ARRAY ARRAY['trading_lock', 'trading_follow_rule', 'trading_follow_instruction',
        'trading_follow_skip', 'trading_publication_sent'] LOOP
        EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON %I FOR EACH ROW '
            'EXECUTE FUNCTION trading_refuse_change()', kept || '_keep', kept);
        EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON %I FOR EACH STATEMENT '
            'EXECUTE FUNCTION trading_refuse_change()', kept || '_no_truncate', kept);
        EXECUTE format('GRANT SELECT, INSERT ON %I TO trading_operations_app', kept);
        EXECUTE format('GRANT SELECT ON %I TO trading_operations_backup, trading_operations_ro', kept);
    END LOOP;
END $$;

GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO trading_operations_backup;

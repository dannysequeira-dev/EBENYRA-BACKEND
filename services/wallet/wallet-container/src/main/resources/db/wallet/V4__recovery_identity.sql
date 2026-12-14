-- ADR-019: the Wallet protects itself when another database has been restored.

-- The fingerprint of the original intent behind each operation that has an effect here.
CREATE TABLE operation_claim (
    tenant_id    uuid        NOT NULL,
    book_id      uuid        NOT NULL,
    operation_id uuid        NOT NULL,
    intent_hash  char(64)    NOT NULL CHECK (intent_hash ~ '^[0-9a-f]{64}$'),
    claimed_at   timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, book_id, operation_id)
);

CREATE TRIGGER operation_claim_append_only BEFORE UPDATE OR DELETE ON operation_claim
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();

-- A new effect exists only with the claim of its operation. Rows older than claims are untouched.
CREATE FUNCTION assert_claimed() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    claimed uuid;
BEGIN
    IF TG_TABLE_NAME = 'fund_hold' THEN
        claimed := NEW.opened_operation_id;
    ELSE
        claimed := NEW.operation_id;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM operation_claim WHERE tenant_id = NEW.tenant_id AND book_id = NEW.book_id
                   AND operation_id = claimed) THEN
        RAISE EXCEPTION '% row has no operation claim', TG_TABLE_NAME;
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER wallet_movement_claimed AFTER INSERT ON wallet_movement
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION assert_claimed();
CREATE CONSTRAINT TRIGGER fund_hold_claimed AFTER INSERT ON fund_hold
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION assert_claimed();

-- The one operation that may end a hold. It is taken before anything irreversible happens elsewhere.
CREATE TABLE hold_decision (
    hold_id      uuid        PRIMARY KEY REFERENCES fund_hold (hold_id),
    tenant_id    uuid        NOT NULL,
    book_id      uuid        NOT NULL,
    operation_id uuid        NOT NULL,
    decided_at   timestamptz NOT NULL DEFAULT now()
);

CREATE TRIGGER hold_decision_append_only BEFORE UPDATE OR DELETE ON hold_decision
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();

CREATE FUNCTION guard_decision_insert() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM fund_hold WHERE hold_id = NEW.hold_id AND tenant_id = NEW.tenant_id
                   AND book_id = NEW.book_id AND state = 'ACTIVE') THEN
        RAISE EXCEPTION 'hold % cannot be decided', NEW.hold_id;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER hold_decision_start BEFORE INSERT ON hold_decision
    FOR EACH ROW EXECUTE FUNCTION guard_decision_insert();

CREATE FUNCTION guard_hold_end() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM hold_decision WHERE hold_id = NEW.hold_id
                   AND operation_id = NEW.terminal_operation_id) THEN
        RAISE EXCEPTION 'hold % is not decided by the operation that ends it', NEW.hold_id;
    END IF;
    RETURN NEW;
END;
$$;

-- Named to run after the transition guard, whose refusals stay the first reported.
CREATE TRIGGER fund_hold_zz_decided BEFORE UPDATE ON fund_hold
    FOR EACH ROW WHEN (NEW.state <> 'ACTIVE') EXECUTE FUNCTION guard_hold_end();

GRANT SELECT, INSERT ON operation_claim, hold_decision TO wallet_app;

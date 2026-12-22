-- A wallet frozen by reconciliation refuses new holds. Existing obligations still settle. There is
-- deliberately no way back: unfreezing needs a governed resolution workflow that does not exist.
ALTER TABLE wallet_account
    ADD COLUMN status        text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'FROZEN')),
    ADD COLUMN frozen_reason text,
    ADD CONSTRAINT frozen_needs_reason CHECK ((status = 'FROZEN') = (frozen_reason IS NOT NULL));

CREATE FUNCTION guard_wallet_freeze() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status = 'FROZEN'
        AND (NEW.status, NEW.frozen_reason) IS DISTINCT FROM (OLD.status, OLD.frozen_reason)
    THEN
        RAISE EXCEPTION 'wallet % cannot be unfrozen', OLD.id;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER wallet_freeze_one_way BEFORE UPDATE ON wallet_account
    FOR EACH ROW EXECUTE FUNCTION guard_wallet_freeze();

CREATE FUNCTION guard_frozen_hold() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM wallet_account WHERE id = NEW.wallet_id AND status = 'FROZEN') THEN
        RAISE EXCEPTION 'wallet % is frozen', NEW.wallet_id;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER fund_hold_not_frozen BEFORE INSERT ON fund_hold
    FOR EACH ROW EXECUTE FUNCTION guard_frozen_hold();

-- The balance assertion is re-run by every movement and hold as well as by the account row, so that
-- forcing it early with SET CONSTRAINTS cannot let a later row escape it.
ALTER TABLE wallet_account
    ADD COLUMN previous_available_minor bigint,
    ADD COLUMN previous_held_minor      bigint;

CREATE FUNCTION remember_previous_balance() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.previous_available_minor := OLD.available_minor;
    NEW.previous_held_minor := OLD.held_minor;
    RETURN NEW;
END $$;

-- Runs after wallet_account_write (triggers fire in name order), which allows one change per
-- transaction, so "previous" always means the state before this transaction.
CREATE TRIGGER wallet_account_zz_previous BEFORE UPDATE ON wallet_account
    FOR EACH ROW EXECUTE FUNCTION remember_previous_balance();

CREATE FUNCTION assert_wallet_explained(target uuid) RETURNS void LANGUAGE plpgsql AS $$
DECLARE
    account         wallet_account%ROWTYPE;
    available_delta numeric;
    held_delta      numeric;
BEGIN
    SELECT * INTO account FROM wallet_account WHERE id = target;
    SELECT coalesce(sum(CASE kind WHEN 'HOLD' THEN -amount_minor
                                  WHEN 'RELEASE' THEN amount_minor
                                  WHEN 'CREDIT' THEN amount_minor ELSE 0 END), 0),
           coalesce(sum(CASE kind WHEN 'HOLD' THEN amount_minor
                                  WHEN 'RELEASE' THEN -amount_minor
                                  WHEN 'CAPTURE' THEN -amount_minor ELSE 0 END), 0)
        INTO available_delta, held_delta
        FROM wallet_movement
        WHERE wallet_id = target AND created_xact = pg_current_xact_id();
    IF account.available_minor - account.previous_available_minor <> available_delta
        OR account.held_minor - account.previous_held_minor <> held_delta THEN
        RAISE EXCEPTION 'wallet % balance change is not explained by its movements', target;
    END IF;
    IF account.held_minor <> (SELECT coalesce(sum(amount_minor), 0) FROM fund_hold
                              WHERE wallet_id = target AND state = 'ACTIVE') THEN
        RAISE EXCEPTION 'wallet % held balance differs from its active holds', target;
    END IF;
END $$;

CREATE OR REPLACE FUNCTION assert_balance_explained() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM assert_wallet_explained(NEW.id);
    RETURN NULL;
END $$;

CREATE OR REPLACE FUNCTION assert_wallet_changed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM wallet_account
                   WHERE id = NEW.wallet_id AND updated_xact = pg_current_xact_id()) THEN
        RAISE EXCEPTION '% row has no matching wallet change', TG_TABLE_NAME;
    END IF;
    PERFORM assert_wallet_explained(NEW.wallet_id);
    RETURN NULL;
END $$;

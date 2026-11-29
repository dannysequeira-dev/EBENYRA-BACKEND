-- A freeze can be released only by a governed maker-checker request: one principal asks, another
-- approves, and both stay on record. Replaces the unconditional one-way rule of V2.
ALTER TABLE wallet_account ADD COLUMN freeze_sequence bigint NOT NULL DEFAULT 0;

CREATE TABLE unfreeze_request (
    id              uuid        PRIMARY KEY,
    tenant_id       uuid        NOT NULL,
    book_id         uuid        NOT NULL,
    wallet_id       uuid        NOT NULL REFERENCES wallet_account (id),
    -- Binds the request to the evidence known when it was made. A later freeze voids it.
    freeze_sequence bigint      NOT NULL,
    requested_by    text        NOT NULL,
    reason          text        NOT NULL CHECK (length(reason) BETWEEN 1 AND 200),
    requested_at    timestamptz NOT NULL DEFAULT now(),
    approved_by     text,
    approved_at     timestamptz,
    approved_xact   xid8,
    UNIQUE (wallet_id, freeze_sequence),
    CHECK (approved_by IS DISTINCT FROM requested_by),
    CHECK ((approved_by IS NULL) = (approved_at IS NULL))
);

CREATE FUNCTION guard_unfreeze_request() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'release evidence cannot be deleted';
    ELSIF TG_OP = 'INSERT' THEN
        IF NEW.approved_by IS NOT NULL THEN
            RAISE EXCEPTION 'a release request opens unapproved';
        END IF;
        NEW.approved_xact := NULL;
    ELSE
        IF OLD.approved_by IS NOT NULL OR NEW.approved_by IS NULL
            OR (NEW.id, NEW.tenant_id, NEW.book_id, NEW.wallet_id, NEW.freeze_sequence,
                NEW.requested_by, NEW.reason, NEW.requested_at)
                IS DISTINCT FROM
               (OLD.id, OLD.tenant_id, OLD.book_id, OLD.wallet_id, OLD.freeze_sequence,
                OLD.requested_by, OLD.reason, OLD.requested_at)
        THEN
            RAISE EXCEPTION 'a release request can only be approved once';
        END IF;
        NEW.approved_xact := pg_current_xact_id();
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER unfreeze_request_guard BEFORE INSERT OR UPDATE OR DELETE ON unfreeze_request
    FOR EACH ROW EXECUTE FUNCTION guard_unfreeze_request();

CREATE OR REPLACE FUNCTION guard_wallet_freeze() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.freeze_sequence < OLD.freeze_sequence THEN
        RAISE EXCEPTION 'wallet % freeze sequence cannot decrease', OLD.id;
    END IF;
    IF OLD.status = 'ACTIVE' AND NEW.status = 'FROZEN' AND NEW.freeze_sequence <= OLD.freeze_sequence THEN
        RAISE EXCEPTION 'wallet % freeze must advance its sequence', OLD.id;
    END IF;
    IF OLD.status = 'FROZEN' AND NEW.status = 'FROZEN'
        AND NEW.frozen_reason IS DISTINCT FROM OLD.frozen_reason THEN
        RAISE EXCEPTION 'wallet % keeps its first freeze reason', OLD.id;
    END IF;
    IF OLD.status = 'FROZEN' AND NEW.status <> 'FROZEN'
        AND NOT EXISTS (SELECT 1 FROM unfreeze_request
                        WHERE wallet_id = OLD.id AND freeze_sequence = OLD.freeze_sequence
                            AND approved_xact = pg_current_xact_id()) THEN
        RAISE EXCEPTION 'wallet % cannot be unfrozen without an approved release', OLD.id;
    END IF;
    RETURN NEW;
END $$;

-- Keyset pagination of the reconciliation audit.
CREATE INDEX wallet_movement_audit ON wallet_movement (wallet_id, id) WHERE journal_id IS NOT NULL;

GRANT SELECT, INSERT, UPDATE ON unfreeze_request TO wallet_app;

-- Review of the fence (L4): reassertion is admitted by the database only in the real reassertion
-- phase. The gate row says REASSERTING also while the control plane is still RESTORING, so that the
-- services can acknowledge it. The transaction therefore also states the phase of its lease
-- ('<epoch>:<mode>:<lease phase>'), and a REASSERT write needs that phase to be REASSERTING.
CREATE OR REPLACE FUNCTION recovery_assert_admitted() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    gate recovery_gate;
    want text := current_setting('ebenyra.admission', true);
    mode text;
BEGIN
    SELECT * INTO gate FROM recovery_gate WHERE singleton FOR SHARE;
    IF want IS NULL OR want = '' THEN
        RAISE EXCEPTION 'RECOVERY_NOT_ADMITTED: % of % has no admission', TG_OP, TG_TABLE_NAME;
    END IF;
    mode := split_part(want, ':', 2);
    IF split_part(want, ':', 1)::bigint <> gate.epoch THEN
        RAISE EXCEPTION 'RECOVERY_NOT_ADMITTED: admitted in epoch %, the gate is in epoch %',
            split_part(want, ':', 1), gate.epoch;
    END IF;
    IF NOT (mode = ANY (TG_ARGV)) THEN
        RAISE EXCEPTION 'RECOVERY_NOT_ADMITTED: mode % may not change %', mode, TG_TABLE_NAME;
    END IF;
    IF mode IN ('REGULAR', 'INTAKE') AND gate.phase <> 'OPEN' THEN
        RAISE EXCEPTION 'RECOVERY_IN_PROGRESS: the gate is %', gate.phase;
    END IF;
    IF mode = 'REASSERT' AND (gate.phase <> 'REASSERTING' OR split_part(want, ':', 3) <> 'REASSERTING') THEN
        RAISE EXCEPTION 'RECOVERY_IN_PROGRESS: the gate is % and the lease phase is %',
            gate.phase, split_part(want, ':', 3);
    END IF;
    RETURN NULL;
END $$;

-- Review of the fence (M2): a freeze changes a wallet, it never creates one.
DROP TRIGGER wallet_account_admitted ON wallet_account;
CREATE TRIGGER wallet_account_insert_admitted AFTER INSERT ON wallet_account
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'REASSERT');
CREATE TRIGGER wallet_account_update_admitted AFTER UPDATE ON wallet_account
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR', 'REASSERT', 'FREEZE');

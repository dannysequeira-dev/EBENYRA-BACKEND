-- Third review of the fence, M4: the database gate is no wider than the application gate.
--
-- A reassertion sends holds, decisions, captures and credits; it never opens a wallet and never takes part in a
-- governed release, so REASSERT may no longer insert a wallet or write an unfreeze request. A freeze may change
-- only what a freeze is: the status, its reason, its sequence and the version. The statement trigger of the gate
-- cannot tell the two apart, so a row trigger does, and it runs before the others (by name).
DROP TRIGGER wallet_account_insert_admitted ON wallet_account;
CREATE TRIGGER wallet_account_insert_admitted AFTER INSERT ON wallet_account
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR');
DROP TRIGGER unfreeze_request_admitted ON unfreeze_request;
CREATE TRIGGER unfreeze_request_admitted AFTER INSERT OR UPDATE ON unfreeze_request
    FOR EACH STATEMENT EXECUTE FUNCTION recovery_assert_admitted('REGULAR');

CREATE FUNCTION recovery_guard_freeze_columns() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF split_part(coalesce(current_setting('ebenyra.admission', true), ''), ':', 2) = 'FREEZE'
       AND (to_jsonb(NEW) - 'status' - 'frozen_reason' - 'freeze_sequence' - 'version' - 'updated_xact')
           IS DISTINCT FROM
           (to_jsonb(OLD) - 'status' - 'frozen_reason' - 'freeze_sequence' - 'version' - 'updated_xact') THEN
        RAISE EXCEPTION 'RECOVERY_NOT_ADMITTED: a freeze changes only the status, its reason, its sequence and the version';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER wallet_account_aa_freeze_columns BEFORE UPDATE ON wallet_account
    FOR EACH ROW EXECUTE FUNCTION recovery_guard_freeze_columns();

-- Replacing or adding a function: the search path is stated again.
DO $$
DECLARE
    target record;
BEGIN
    FOR target IN
        SELECT p.oid::regprocedure AS signature
        FROM pg_proc p
        WHERE p.pronamespace = to_regnamespace(current_schema()) AND p.proname LIKE 'recovery\_%'
    LOOP
        EXECUTE format('ALTER FUNCTION %s SET search_path = %I, pg_temp', target.signature, current_schema());
    END LOOP;
END $$;

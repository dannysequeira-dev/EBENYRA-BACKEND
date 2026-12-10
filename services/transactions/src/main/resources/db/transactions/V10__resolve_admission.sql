-- ADR-024: the admission mode RESOLVE. Recovery of an unfinished operation reads what an owner holds and
-- records what Transactions concluded. It is admitted by the database only while the gate row is
-- REASSERTING and the lease itself is in the reassertion phase, as for REASSERT, and it never reopens
-- ordinary intake. No table accepts RESOLVE yet: the triggers that name it come with the records that use it.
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
    IF mode IN ('REASSERT', 'RESOLVE')
            AND (gate.phase <> 'REASSERTING' OR split_part(want, ':', 3) <> 'REASSERTING') THEN
        RAISE EXCEPTION 'RECOVERY_IN_PROGRESS: the gate is % and the lease phase is %',
            gate.phase, split_part(want, ':', 3);
    END IF;
    IF mode = 'QUARANTINE' AND split_part(want, ':', 3) <> 'RECONCILING' THEN
        RAISE EXCEPTION 'RECOVERY_IN_PROGRESS: a quarantine needs the lease phase RECONCILING, it is %',
            split_part(want, ':', 3);
    END IF;
    RETURN NULL;
END $$;

-- Replacing a function clears its settings, so the search path is stated again.
DO $$
BEGIN
    EXECUTE format('ALTER FUNCTION recovery_assert_admitted() SET search_path = %I, pg_temp', current_schema());
END $$;

-- Review of the fence, second round.
--
-- L3: the gate never moves back to an earlier control head. The head is '<sequence>:<digest>' and the
-- sequence of the control log only grows, so a gate that follows an older state than it already
-- followed is a lease that was set back or a row that was written by hand.
-- L1: no financial table can be truncated by one statement, whoever runs it.
-- L2: the functions of the gate resolve every name in their own schema and never in a temporary one.
CREATE OR REPLACE FUNCTION recovery_guard_gate() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.singleton IS DISTINCT FROM OLD.singleton THEN
        RAISE EXCEPTION 'the recovery gate is one row';
    END IF;
    IF NEW.epoch < OLD.epoch THEN
        RAISE EXCEPTION 'the recovery epoch never decreases';
    END IF;
    IF NEW.control_head !~ '^[0-9]{1,18}:' OR OLD.control_head !~ '^[0-9]{1,18}:' THEN
        RAISE EXCEPTION 'the control head of the recovery gate is <sequence>:<digest>';
    END IF;
    IF split_part(NEW.control_head, ':', 1)::bigint < split_part(OLD.control_head, ':', 1)::bigint THEN
        RAISE EXCEPTION 'the control head of the recovery gate never goes back';
    END IF;
    IF NEW.phase = 'OPEN' AND NEW.epoch > 0 AND NEW.authorization_digest IS NULL THEN
        RAISE EXCEPTION 'an open gate carries the authorization that opened it';
    END IF;
    RETURN NEW;
END $$;

-- Every table of the service except the history of the migrations. A table added later needs the same
-- trigger; the integration tests list the tables and fail for one that has none. The owner can still
-- drop or disable a trigger: this makes truncation an explicit act and not a statement that works.
DO $$
DECLARE
    target record;
BEGIN
    FOR target IN
        SELECT c.relname
        FROM pg_class c
        WHERE c.relnamespace = to_regnamespace(current_schema())
          AND c.relkind IN ('r', 'p')
          AND c.relname NOT IN ('flyway_schema_history', 'recovery_gate', 'recovery_gate_event')
    LOOP
        EXECUTE format(
            'CREATE TRIGGER %I BEFORE TRUNCATE ON %I FOR EACH STATEMENT EXECUTE FUNCTION recovery_reject_mutation()',
            target.relname || '_no_truncate', target.relname);
    END LOOP;
END $$;

-- A temporary table named like a gate table is searched first by default. These functions look in the
-- schema of the service and only then in the temporary one. A later CREATE OR REPLACE of one of
-- them must say this again, because replacing a function clears its settings.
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

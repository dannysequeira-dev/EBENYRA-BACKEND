-- Finding L7 of the independent review.
--
-- The findings of a run are written in the transaction that keeps the run row, and the deferred trigger of V7 checks at
-- commit that the run row has exactly the findings that it states. A finding added later, in another transaction, to
-- a run row that is already committed would make the count disagree after the fact, and is refused here: the findings
-- of a run are as final as the run.
--
-- A row that this transaction wrote has this transaction as its writer; a row of an earlier transaction does not.
-- The writer of a row is a system column, which a role limited to some columns of the table (the runtime role, when the
-- statements are hidden from it) cannot select. The function therefore runs with the rights of the role that owns it,
-- reads nothing but that one fact and writes nothing, and its search path is fixed.
CREATE FUNCTION guard_run_finding_insert() RETURNS trigger LANGUAGE plpgsql
    SECURITY DEFINER SET search_path = public, pg_temp AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM incident_evidence run_row
               WHERE run_row.incident_id = NEW.incident_id AND run_row.kind = 'RUN' AND run_row.item_key = NEW.run_key
                 AND run_row.xmin::text <> pg_current_xact_id()::xid::text) THEN
        RAISE EXCEPTION 'a finding is written with its run: the run % is already committed', NEW.run_key;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER run_finding_with_its_run BEFORE INSERT ON run_finding
    FOR EACH ROW EXECUTE FUNCTION guard_run_finding_insert();

-- ADR-019: a reservation returns to RESERVED only with the rejection of the kind of decision that it
-- was waiting for, in the same transaction. A pending finalization is returned by a rejected
-- finalization and a pending release by a rejected cancellation.
CREATE OR REPLACE FUNCTION assert_returned_by_rejection() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM money_operation WHERE reservation_id = NEW.reservation_id
                   AND status = 'REJECTED' AND updated_at = now()
                   AND ((OLD.state = 'FINALIZE_PENDING'
                           AND type IN ('FINALIZE_WIN', 'FINALIZE_LOSS', 'FINALIZE_PAYOUT'))
                       OR (OLD.state = 'RELEASE_PENDING' AND type = 'CANCEL'))) THEN
        RAISE EXCEPTION 'reservation % returns to reserved only with a rejected decision of its own kind',
            NEW.reservation_id;
    END IF;
    RETURN NULL;
END $$;

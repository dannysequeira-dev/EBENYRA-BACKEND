-- The checkpoint sequence advances only when a backup set is durably registered. Both sides are
-- checked at commit: the head moves by one and names a registered set, and no set is registered
-- without the head reaching its number.

CREATE FUNCTION require_registered_checkpoint() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.latest_checkpoint_seq <> OLD.latest_checkpoint_seq
            AND (NEW.latest_checkpoint_seq <> OLD.latest_checkpoint_seq + 1
                OR NOT EXISTS (SELECT 1 FROM backup_registration
                    WHERE state = 'REGISTERED' AND checkpoint_seq = NEW.latest_checkpoint_seq)) THEN
        RAISE EXCEPTION 'the checkpoint sequence advances by one and needs a registered backup set';
    END IF;
    RETURN NULL;
END $$;

CREATE FUNCTION require_head_to_reach_checkpoint() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.state = 'REGISTERED'
            AND NOT EXISTS (SELECT 1 FROM control_head WHERE latest_checkpoint_seq >= NEW.checkpoint_seq) THEN
        RAISE EXCEPTION 'a registered backup set needs the control head to reach its sequence';
    END IF;
    RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER control_head_checkpoint AFTER UPDATE ON control_head
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION require_registered_checkpoint();
CREATE CONSTRAINT TRIGGER backup_registration_counted AFTER UPDATE ON backup_registration
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION require_head_to_reach_checkpoint();

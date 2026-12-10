-- Third review, L1: a freeze that Reconciliation applied again after a regression starts a new baseline. A
-- Wallet restored from sequence 5 to 3 and frozen again at 4 would otherwise be found "regressed" again after
-- a governed release, because 4 is below the 5 that was recorded before the restore. From a baseline on, the
-- wallet is judged by the sequences recorded since it. Rows stay evidence and are never changed.
ALTER TABLE wallet_freeze_record DROP CONSTRAINT wallet_freeze_record_pkey;
ALTER TABLE wallet_freeze_record
    ADD COLUMN id       bigint  GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ADD COLUMN baseline boolean NOT NULL DEFAULT false;
CREATE INDEX wallet_freeze_record_wallet ON wallet_freeze_record (wallet_id, id);

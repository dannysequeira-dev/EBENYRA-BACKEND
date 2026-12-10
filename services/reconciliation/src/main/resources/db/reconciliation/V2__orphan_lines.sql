-- Player cash lines that no wallet of the scope explains: an unknown reference, or a wallet in
-- another currency. They are evidence too, even when there is no wallet to freeze.
ALTER TABLE discrepancy
    ALTER COLUMN wallet_id DROP NOT NULL,
    ADD COLUMN account_ref text,
    ADD COLUMN currency    char(3),
    DROP CONSTRAINT discrepancy_kind_check,
    ADD CONSTRAINT discrepancy_kind_check CHECK (kind IN (
        'MOVEMENT_WITHOUT_JOURNAL', 'JOURNAL_WITHOUT_MOVEMENT', 'AMOUNT_MISMATCH',
        'OPERATION_MISMATCH', 'BALANCE_MISMATCH', 'ORPHAN_LEDGER_ACCOUNT')),
    ADD CONSTRAINT discrepancy_subject CHECK (
        CASE WHEN kind = 'ORPHAN_LEDGER_ACCOUNT' THEN account_ref IS NOT NULL AND currency IS NOT NULL
             ELSE wallet_id IS NOT NULL END);

ALTER TABLE reconciliation_run
    ADD COLUMN orphans int NOT NULL DEFAULT 0,
    ADD CONSTRAINT passed_has_no_orphan CHECK (status <> 'PASSED' OR orphans = 0);

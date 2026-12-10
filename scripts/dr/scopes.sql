-- The scopes that a backup set holds: one query per database, run against the restored SCRATCH COPY of that database by
-- the backup job and again by the independent verifier (scripts/dr/lib.sh, dr_scopes), and by the Java port of both
-- (tests/financial-e2e DrillBackup). Derivation distinct-tenant-book/1 of the ebenyra-backup/3 manifest
-- (docs/adr/ADR-022-recovery-scope-coverage.md): the distinct lowercase tenant_id.book_id pairs of the tables listed
-- here, nothing else. Changing a query or a table list changes what a manifest means: it needs a new derivation
-- version, never an edit of this one.
--
-- Each section starts with a marker line and holds exactly one statement. Only tables that state a tenant and a book
-- of money are listed; the outbox tables are not, because they repeat what these state.

-- scope-source: ledger
SELECT lower(tenant_id::text || '.' || book_id::text) FROM journal ORDER BY 1;

-- scope-source: wallet
SELECT lower(tenant_id::text || '.' || book_id::text) FROM wallet_account
UNION SELECT lower(tenant_id::text || '.' || book_id::text) FROM fund_hold
UNION SELECT lower(tenant_id::text || '.' || book_id::text) FROM wallet_movement
UNION SELECT lower(tenant_id::text || '.' || book_id::text) FROM command_receipt
UNION SELECT lower(tenant_id::text || '.' || book_id::text) FROM operation_claim
UNION SELECT lower(tenant_id::text || '.' || book_id::text) FROM hold_decision
UNION SELECT lower(tenant_id::text || '.' || book_id::text) FROM unfreeze_request
ORDER BY 1;

-- scope-source: transactions
SELECT lower(tenant_id::text || '.' || book_id::text) FROM money_operation
UNION SELECT lower(tenant_id::text || '.' || book_id::text) FROM reservation
UNION SELECT lower(tenant_id::text || '.' || book_id::text) FROM intent_decision
ORDER BY 1;

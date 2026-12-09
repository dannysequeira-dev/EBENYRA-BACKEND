-- ADR-024 slice H1-C: reassertion is complete only with evidence that every unfinished operation was examined.
--
-- Three additions, none of which changes a kept row:
--
--   * ebenyra-recovery-reassertion-pass/2 adds the inventory of the unfinished operations that the pass began with
--     (count, digest of the sorted lines of its operations), how many of them the pass examined and how many were left
--     unfinished. A pass/1 is kept as it was: the new columns are NULL for it, and it is never read as a pass that
--     examined operations.
--   * ebenyra-recovery-operation/1 states what one pass concluded about one operation: a row of its own, of the item
--     type REASSERTION_OPERATION, kept under the key operation/<pass>/<operation>.
--   * ebenyra-recovery-run/3 adds the pending operations that the run read (count, digest of their sorted
--     identifiers). A run/2 is kept as it was: the new columns are NULL for it. The version of the statement stays 2
--     in the column statement_version, which says that the run holds a ticket and states counters; whether it also
--     states pending operations is whether its pending columns are set.
--
-- As in V6 and V7 the summary is what the decisions read and the CHECK constraints bind the summary columns to each
-- other, not to the body, so that a decision never parses a kept statement again. The binding that an authority is
-- shown is built from the statements and compared with the summary before it is served.

ALTER TABLE incident_evidence
    -- A run/3.
    ADD COLUMN run_pending_count     bigint,
    ADD COLUMN run_pending_digest    char(64),
    -- A pass/2.
    ADD COLUMN pass_inventory_count  bigint,
    ADD COLUMN pass_inventory_digest char(64),
    ADD COLUMN pass_unfinished_after bigint,
    ADD COLUMN pass_examined         bigint,
    -- An operation/1: the operation is cmd_operation and its pass is pass_no.
    ADD COLUMN op_scope              text,
    ADD COLUMN op_type               text,
    ADD COLUMN op_step_before        text,
    ADD COLUMN op_step_after         text,
    ADD COLUMN op_class              text,
    ADD COLUMN op_receipts_digest    char(64);

-- The digest of no line at all: the digest that nothing is stated as having been read or examined.
CREATE FUNCTION empty_digest() RETURNS char(64) LANGUAGE sql IMMUTABLE AS $$
    SELECT 'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855'::char(64)
$$;

ALTER TABLE incident_evidence
    -- Pending operations are stated together, by a run that holds a ticket, and are bounded.
    ADD CONSTRAINT incident_evidence_run_pending CHECK (
        (run_pending_count IS NULL AND run_pending_digest IS NULL)
        OR (coalesce(statement_version, 0) = 2 AND run_pending_count IS NOT NULL AND run_pending_digest IS NOT NULL
            AND run_pending_count BETWEEN 0 AND 100000
            AND run_pending_digest ~ '^[0-9a-f]{64}$'
            AND (run_pending_count > 0 OR run_pending_digest = empty_digest()))),
    -- An inventory is stated together by a pass, and a pass never examines more than it began with.
    ADD CONSTRAINT incident_evidence_pass_inventory CHECK (
        CASE
            WHEN pass_inventory_count IS NULL THEN pass_inventory_digest IS NULL AND pass_unfinished_after IS NULL
                AND pass_examined IS NULL
            ELSE item_type = 'REASSERTION_PASS' AND pass_inventory_digest IS NOT NULL
                AND pass_inventory_digest ~ '^[0-9a-f]{64}$'
                AND pass_unfinished_after IS NOT NULL AND pass_examined IS NOT NULL
                AND pass_inventory_count BETWEEN 0 AND 100000
                AND pass_unfinished_after BETWEEN 0 AND 100000
                AND pass_examined BETWEEN 0 AND pass_inventory_count
                AND (pass_inventory_count > 0 OR pass_inventory_digest = empty_digest())
        END),
    -- A pass that applied nothing and has nothing to retry is a finished pass, and a finished pass examined every
    -- operation that it began with. (Transactions counts an operation that it must read again as a step to retry.)
    ADD CONSTRAINT incident_evidence_pass_finished_examined CHECK (
        pass_inventory_count IS NULL OR progressed > 0 OR retrying > 0 OR pass_examined = pass_inventory_count),
    -- An operation/1 states every field, a known class and step, and is at DONE exactly when it is CONFIRMED.
    ADD CONSTRAINT incident_evidence_operation CHECK (
        CASE
            WHEN item_type = 'REASSERTION_OPERATION' THEN pass_no IS NOT NULL AND pass_no >= 1
                AND cmd_operation IS NOT NULL AND op_scope IS NOT NULL AND op_type IS NOT NULL
                AND op_step_before IS NOT NULL AND op_step_after IS NOT NULL AND op_class IS NOT NULL
                AND op_receipts_digest IS NOT NULL
                AND op_scope ~ '^[A-Za-z0-9._+-]{1,80}$' AND op_type ~ '^[A-Z_]{1,40}$'
                AND op_step_before IN ('WALLET_VERIFY', 'WALLET_HOLD', 'WALLET_BIND', 'LEDGER_POST', 'LEDGER_REVERSE',
                    'WALLET_CAPTURE', 'WALLET_CREDIT', 'WALLET_RELEASE', 'DONE')
                AND op_step_after IN ('WALLET_VERIFY', 'WALLET_HOLD', 'WALLET_BIND', 'LEDGER_POST', 'LEDGER_REVERSE',
                    'WALLET_CAPTURE', 'WALLET_CREDIT', 'WALLET_RELEASE', 'DONE')
                AND op_class IN ('CONFIRMED', 'DEFINITIVE_REFUSAL', 'REFUSAL_AFTER_EFFECT', 'IDENTITY_CONFLICT',
                    'UNCERTAIN', 'UNDISPATCHED', 'MISSING_RECEIPT_UNCERTAIN', 'COMPETING_DECISION', 'LEGACY',
                    'QUARANTINED', 'RECOVERY_BLOCKED')
                AND (op_class = 'CONFIRMED') = (op_step_after = 'DONE')
                AND op_receipts_digest ~ '^[0-9a-f]{64}$'
            ELSE op_scope IS NULL AND op_type IS NULL AND op_step_before IS NULL AND op_step_after IS NULL
                AND op_class IS NULL AND op_receipts_digest IS NULL
        END);

-- The two constraints below list the item types: they are replaced so that the new type is known to both, and so
-- that a type that neither knows is refused (the earlier summary check had no case for it and let it pass).
ALTER TABLE incident_evidence
    DROP CONSTRAINT incident_evidence_type_kind,
    DROP CONSTRAINT incident_evidence_summary_complete;

ALTER TABLE incident_evidence
    ADD CONSTRAINT incident_evidence_type_kind CHECK (
        (item_type = 'RUN' AND kind = 'RUN')
        OR (item_type IN ('QUARANTINE', 'QUARANTINE_APPLIED') AND kind = 'QUARANTINE')
        OR (item_type IN ('REASSERTION_STEP', 'REASSERTION_PASS', 'REASSERTION_OPERATION') AND kind = 'REASSERTION')
        OR (item_type IN ('ESCALATION', 'ESCALATION_RESOLUTION', 'ESCALATION_REVIEW') AND kind = 'ESCALATION')),
    ADD CONSTRAINT incident_evidence_summary_complete CHECK (
        CASE item_type
            WHEN 'RUN' THEN run_id IS NOT NULL AND run_digest IS NOT NULL AND run_checkpoint IS NOT NULL
            WHEN 'QUARANTINE' THEN finding_id IS NOT NULL AND proposal IS NOT NULL AND q_category IS NOT NULL
                AND q_subject IS NOT NULL AND q_expected_operation IS NOT NULL AND q_intent_hash IS NOT NULL
                AND q_scope IS NOT NULL
            WHEN 'QUARANTINE_APPLIED' THEN finding_id IS NOT NULL AND proposal IS NOT NULL
            WHEN 'REASSERTION_STEP' THEN cmd_owner IS NOT NULL AND cmd_operation IS NOT NULL
                AND cmd_step IS NOT NULL AND step_outcome IS NOT NULL
            WHEN 'REASSERTION_PASS' THEN pass_no IS NOT NULL AND pass_scope IS NOT NULL AND progressed IS NOT NULL
                AND retrying IS NOT NULL AND escalations_stated IS NOT NULL AND escalations_digest IS NOT NULL
            WHEN 'REASSERTION_OPERATION' THEN pass_no IS NOT NULL AND cmd_operation IS NOT NULL
                AND op_class IS NOT NULL
            WHEN 'ESCALATION' THEN escalation_id IS NOT NULL AND cmd_owner IS NOT NULL
                AND cmd_operation IS NOT NULL AND cmd_step IS NOT NULL AND escalation_reason IS NOT NULL
            WHEN 'ESCALATION_RESOLUTION' THEN escalation_id IS NOT NULL AND pass_no IS NOT NULL
            WHEN 'ESCALATION_REVIEW' THEN escalation_id IS NOT NULL AND review_disposition IS NOT NULL
            ELSE false
        END);

-- A pass states its operations in the control plane once: one statement per operation and pass, whatever its key.
CREATE UNIQUE INDEX incident_evidence_operation_once
    ON incident_evidence (incident_id, pass_no, cmd_operation) WHERE item_type = 'REASSERTION_OPERATION';

-- The operations of a pass are found by the pass, and an escalation's operation by the operation.
CREATE INDEX incident_evidence_operation_by_pass
    ON incident_evidence (incident_id, pass_no) WHERE item_type = 'REASSERTION_OPERATION';

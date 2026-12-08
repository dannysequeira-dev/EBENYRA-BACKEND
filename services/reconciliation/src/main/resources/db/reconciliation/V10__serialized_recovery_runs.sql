-- Findings L1 and L3 of the independent review.
--
-- The control plane orders the runs of one scope by a ticket that it issues before a run reads anything, and a
-- recovery run states the ticket that it holds (ebenyra-recovery-run/2). The ticket is kept with the run.
--
-- Only one recovery run of an incident and a scope can be running at a time. A second one would read while the first
-- still does, so the order of their tickets would say nothing of the order of what they read. The index fails the
-- migration if two recovery runs of one incident and scope are RUNNING now: such a run must be ended by an operator
-- first. A run that is left RUNNING by a crash also blocks the next recovery run of its incident and scope, which
-- is the safe direction; nothing ends it by itself.

ALTER TABLE reconciliation_run
    ADD COLUMN run_sequence bigint CHECK (run_sequence >= 1),
    ADD CONSTRAINT routine_run_has_no_ticket CHECK (mode = 'RECOVERY' OR run_sequence IS NULL);

CREATE UNIQUE INDEX reconciliation_one_running_recovery_run
    ON reconciliation_run (incident_id, tenant_id, book_id)
    WHERE mode = 'RECOVERY' AND status = 'RUNNING';

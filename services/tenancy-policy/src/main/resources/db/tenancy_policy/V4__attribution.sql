-- C3 (T307): a change is made by a person through a workload. Histories keep both, with the decision of S02 behind it.
-- Rows of before keep no value: they were made by a workload acting for itself.
ALTER TABLE audit_record
    ADD COLUMN scope_kind    text CHECK (scope_kind IN ('PLATFORM', 'TENANT', 'BOOK')),
    ADD COLUMN workload      text,
    ADD COLUMN decision_id   uuid,
    ADD COLUMN grant_version bigint;

-- The scope kind tells the namespace of the requester: a pending request without it can be decided by nobody.
ALTER TABLE change_request
    ADD COLUMN requester_scope_kind  text CHECK (requester_scope_kind IN ('PLATFORM', 'TENANT', 'BOOK')),
    ADD COLUMN requester_workload    text,
    ADD COLUMN requester_decision_id uuid;

ALTER TABLE change_decision
    ADD COLUMN approver_workload      text,
    ADD COLUMN approver_decision_id   uuid,
    ADD COLUMN requester_authority_id uuid;

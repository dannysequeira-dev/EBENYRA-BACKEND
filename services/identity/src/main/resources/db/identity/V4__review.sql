-- Review of C3 slice (b).

-- H1: nobody gets authority by their own invitation or request.
ALTER TABLE invitation ADD CONSTRAINT invitation_not_own CHECK (
    subject_id IS NULL
    OR (subject_id IS DISTINCT FROM inviter_id AND subject_id IS DISTINCT FROM approver_id));
ALTER TABLE access_grant ADD CONSTRAINT grant_not_requested_by_subject CHECK (
    requested_by IS NULL OR subject_id IS DISTINCT FROM requested_by);

-- H2: the enrolment after a reset is bound to the credential version that the reset left.
ALTER TABLE invitation ADD COLUMN reset_version bigint;

-- The permission that S01 asks of the workload that hands over a statement clearing its alarm. No role holds it.
INSERT INTO permission (name, audiences, scope_kinds, risk, states, two_person)
    SELECT 'tenancy:witness.clear', audiences, scope_kinds, 'SENSITIVE', states, two_person
    FROM permission WHERE name = 'tenancy:directory.read';

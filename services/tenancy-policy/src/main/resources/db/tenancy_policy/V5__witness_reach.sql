-- When the copy of S01 last reached the end of what S02 held. S02 does not finish an import on a copy that never did.
ALTER TABLE identity_witness ADD COLUMN copied_at timestamptz;
GRANT UPDATE (copied_at) ON identity_witness TO tenancy_policy_app;

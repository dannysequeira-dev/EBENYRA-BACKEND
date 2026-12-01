-- A key that was revoked for rotation can later be found compromised, which has effects of its own.
-- One revocation is therefore recorded per key version and reason. Rows stay append-only.

ALTER TABLE key_revocation DROP CONSTRAINT key_revocation_pkey;
ALTER TABLE key_revocation ADD CONSTRAINT key_revocation_pkey PRIMARY KEY (key_id, key_version, reason);
ALTER TABLE key_revocation ADD CONSTRAINT key_revocation_reason_known
    CHECK (reason IN ('ROTATED', 'COMPROMISED', 'PERSONNEL'));

ALTER TABLE approval ADD CONSTRAINT approval_role_known CHECK (role IN ('TECHNICAL', 'FINANCIAL'));

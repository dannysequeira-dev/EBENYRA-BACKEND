-- Third review, H2: a finding states the one quarantine that may stand for it. The recovery control plane
-- accepts a quarantine for a finding only when it equals this proposal. A finding with no proposal cannot be
-- resolved by quarantine at all.
ALTER TABLE discrepancy
    ADD COLUMN quarantine_proposal text
    CHECK (quarantine_proposal IS NULL OR quarantine_proposal ~
        '^(OPERATION|RESERVATION|LEGACY):[0-9a-f-]{36}:[0-9a-f-]{36}:[0-9a-f]{64}$');

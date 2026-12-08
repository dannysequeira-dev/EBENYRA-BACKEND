package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.platform.core.ErrorKind;
import com.ebenyra.platform.core.Problem;

/**
 * A submission that would exceed a limit on the evidence of one incident. It is a 409 with the code
 * {@code EVIDENCE_LIMIT}. The evidence is not kept, the refusal is entered in the control log, and the incident can
 * no longer be authorized: leaving the refused evidence out must never make an incident eligible.
 */
public final class EvidenceLimitExceeded extends Problem {

    /** Which limit was exceeded. */
    public enum Limit {
        RUNS_PER_SCOPE,
        BYTES_PER_INCIDENT,
        FINDINGS_PER_INCIDENT
    }

    private final Limit limit;

    public EvidenceLimitExceeded(Limit limit, String message) {
        super(ErrorKind.CONFLICT, "EVIDENCE_LIMIT", message, false);
        this.limit = limit;
    }

    public Limit limit() {
        return limit;
    }
}

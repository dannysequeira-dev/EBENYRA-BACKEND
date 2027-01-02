package com.ebenyra.identity.domain;

/** Only an active subject signs in. A locked or disabled one is never changed by its own recovery. */
public enum SubjectState {
    PENDING,
    ACTIVE,
    EXPIRED,
    LOCKED,
    DISABLED,
    RECOVERY_HOLD
}

package com.ebenyra.recoverycontrol.domain;

/** Where an environment stands. */
public enum RecoveryPhase {
    /** Before the first recovery epoch. */
    LEGACY,
    OPEN,
    FENCING,
    FENCED,
    RESTORING,
    REASSERTING,
    RECONCILING,
    AWAITING_AUTHORIZATION
}

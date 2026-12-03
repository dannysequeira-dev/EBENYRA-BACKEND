package com.ebenyra.recoverycontrol.domain;

import java.time.Instant;

/**
 * When and by which control log entry an epoch was reopened. A service judges the expiry of the
 * approvals at this time.
 */
public record ReopeningRecord(long logSequence, Instant at) {}

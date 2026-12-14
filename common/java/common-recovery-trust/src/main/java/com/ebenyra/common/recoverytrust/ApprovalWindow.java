package com.ebenyra.common.recoverytrust;

import java.time.Duration;

/**
 * How long an approval may be valid and how far the clocks of its signer and its verifier may differ.
 * The control plane judges an approval with these when it consumes it, and a service judges it with
 * the same values at the signed reopening time.
 */
public final class ApprovalWindow {

    /** The longest window between the issue and the expiry of an approval. */
    public static final Duration LONGEST_VALIDITY = Duration.ofHours(24);

    /** How far the clock of a signer may differ. */
    public static final Duration CLOCK_SKEW = Duration.ofSeconds(120);

    private ApprovalWindow() {}
}

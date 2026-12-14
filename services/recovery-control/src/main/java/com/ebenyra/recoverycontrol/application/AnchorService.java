package com.ebenyra.recoverycontrol.application;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.recoverytrust.LeaseStatement;
import com.ebenyra.recoverycontrol.application.port.AnchorMetrics;
import com.ebenyra.recoverycontrol.application.port.AnchorSigner;
import com.ebenyra.recoverycontrol.application.port.ControlClock;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.HeadAnchor;
import com.ebenyra.recoverycontrol.domain.AnchorFailure;
import com.ebenyra.recoverycontrol.domain.AnchoredCommitment;
import com.ebenyra.recoverycontrol.domain.ControlIdentity;
import com.ebenyra.recoverycontrol.domain.HeadCommitment;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The control plane's use of an independent anchor (ADR-023). It commits the position of its own hash-chained control
 * log to the anchor, and refuses to give a lease when the anchor shows that this control plane was restored or forked.
 *
 * <ul>
 *   <li><b>Before an opening lease is signed, its log position is anchored.</b> An {@code OPEN} lease is not signed unless
 *       the anchor holds a commitment at or beyond the position that the lease states. A lease of any other phase is
 *       given without waiting for the anchor, because fencing is the safe direction; the position is anchored when it
 *       can be.
 *   <li><b>Verification.</b> The newest commitment is read and compared with the local log: a commitment beyond the
 *       local log is {@code ROLLBACK_DETECTED} (this control plane's database is older than what it committed), and a
 *       local entry that differs from the committed digest at the committed position is {@code FORK_DETECTED}. Both are
 *       sticky: nothing in this process clears them, every lease is refused, and the services fence when their lease
 *       runs out. A person decides what to do (the runbook describes the governed re-anchor, which is not built).
 *   <li><b>Outage.</b> An anchor that cannot be read is not a rollback and not a pass. Opening leases are refused once
 *       the last good verification is older than the grace period; leases of other phases continue.
 *   <li><b>A shrinking anchor</b> (its newest commitment is behind one that this process has seen) is
 *       {@code ANCHOR_REGRESSION}, also sticky.
 * </ul>
 *
 * <p>With no anchor configured this is inert and says so: a restore of the control plane's own database, and a rollback of
 * the whole stack, are then not detected by anything, and no document may claim otherwise.
 */
public final class AnchorService implements LeaseService.Guard {

    private static final Logger LOG = LoggerFactory.getLogger(AnchorService.class);

    /** What the control plane knows about the anchor. */
    public enum State {
        /** No anchor is configured. Rollback of the control plane is not detected. */
        DISABLED,
        /** No verification has succeeded yet, or the last ones failed. */
        UNVERIFIED,
        VERIFIED,
        /** The anchor holds a commitment beyond this control plane's log. Sticky. */
        ROLLBACK_DETECTED,
        /** This control plane's log differs from what was committed. Sticky. */
        FORK_DETECTED,
        /** The anchor holds less than it was seen to hold. Sticky. */
        ANCHOR_REGRESSION;

        boolean sticky() {
            return this == ROLLBACK_DETECTED || this == FORK_DETECTED || this == ANCHOR_REGRESSION;
        }
    }

    /** Code of the refusal when a rollback, a fork or a shrinking anchor was detected. */
    public static final String ROLLBACK = "RECOVERY_ANCHOR_ROLLBACK_DETECTED";

    /** Code of the refusal of an opening lease when the anchor cannot be relied on. */
    public static final String UNAVAILABLE = "RECOVERY_ANCHOR_UNAVAILABLE";

    private final HeadAnchor anchor;
    private final AnchorSigner signer;
    private final ControlLog log;
    private final ControlClock clock;
    private final ControlIdentity identity;
    private final AnchorMetrics metrics;
    private final Duration verifyEvery;
    private final Duration grace;

    private State state;
    private Instant verifiedAt;
    private AnchoredCommitment newest;
    private long highestSeen;

    /**
     * @param anchor null when no anchor is configured
     * @param verifyEvery the longest that a leased decision relies on an earlier verification
     * @param grace how long verifications may keep failing before opening leases are refused
     */
    public AnchorService(
            HeadAnchor anchor,
            AnchorSigner signer,
            ControlLog log,
            ControlClock clock,
            ControlIdentity identity,
            AnchorMetrics metrics,
            Duration verifyEvery,
            Duration grace) {
        this.anchor = anchor;
        this.signer = signer;
        this.log = log;
        this.clock = clock;
        this.identity = identity;
        this.metrics = metrics;
        this.verifyEvery = verifyEvery;
        this.grace = grace;
        this.state = anchor == null ? State.DISABLED : State.UNVERIFIED;
        if (anchor != null && (signer == null || !signer.available())) {
            throw new IllegalStateException("An anchor is configured without a key to sign what it receives");
        }
    }

    public synchronized State state() {
        return state;
    }

    /** Reads the anchor and compares it with the local log. Called at startup and on a schedule. */
    public synchronized State verify() {
        if (anchor == null || state.sticky()) {
            return state;
        }
        Optional<AnchoredCommitment> held;
        try {
            held = anchor.latest();
        } catch (AnchorFailure failure) {
            metrics.failed(failure.kind().name());
            LOG.error("The anchor could not be verified: {} ({})", failure.kind(), failure.getMessage());
            if (failure.kind() == AnchorFailure.Kind.CORRUPT) {
                // A chain that does not verify is not a pass, and no later read makes it one by itself.
                return become(State.ANCHOR_REGRESSION);
            }
            // Neither a pass nor a rollback: nothing is known. The last good verification still counts, within the
            // grace.
            state = State.UNVERIFIED;
            metrics.verified(state.name());
            return state;
        }
        long heldSequence = held.map(c -> c.commitment().anchorSequence()).orElse(0L);
        if (heldSequence < highestSeen) {
            LOG.error("The anchor holds commitment {} but {} was seen: the anchor shrank", heldSequence, highestSeen);
            return become(State.ANCHOR_REGRESSION);
        }
        highestSeen = heldSequence;
        newest = held.orElse(null);
        if (held.isPresent()) {
            HeadCommitment committed = held.get().commitment();
            if (!committed.environment().equals(identity.environment())
                    || !committed.deployment().equals(identity.deployment())) {
                LOG.error("The anchor holds commitments of another environment or deployment");
                return become(State.FORK_DETECTED);
            }
            long local = log.latest().sequence();
            if (committed.logSequence() > local) {
                LOG.error(
                        "CONTROL PLANE ROLLBACK DETECTED: the anchor holds log position {} and this control plane's log ends"
                                + " at {}",
                        committed.logSequence(),
                        local);
                return become(State.ROLLBACK_DETECTED);
            }
            if (!log.digestAt(committed.logSequence()).equals(Optional.of(committed.logDigest()))) {
                LOG.error(
                        "CONTROL PLANE FORK DETECTED: this control plane's log entry {} is not the one that was committed",
                        committed.logSequence());
                return become(State.FORK_DETECTED);
            }
        }
        verifiedAt = clock.now();
        state = State.VERIFIED;
        metrics.verified(state.name());
        return state;
    }

    private State become(State next) {
        state = next;
        metrics.verified(next.name());
        return next;
    }

    /** Refuses or allows the signing of a lease. The state is the one that the lease states. */
    @Override
    public synchronized void beforeSigning(LeaseStatement statement) {
        if (anchor == null) {
            return;
        }
        refuseIfDetected();
        Instant now = clock.now();
        if (verifiedAt == null || Duration.between(verifiedAt, now).compareTo(verifyEvery) > 0) {
            verify();
            refuseIfDetected();
        }
        boolean opening = statement.phase().equals("OPEN");
        boolean reliable =
                verifiedAt != null && Duration.between(verifiedAt, now).compareTo(grace) <= 0;
        if (opening && !reliable) {
            throw unavailable("The anchor has not been verified within the grace period");
        }
        long position = positionOf(statement.controlHead());
        long anchored = newest == null ? 0 : newest.commitment().logSequence();
        if (position <= anchored) {
            return;
        }
        try {
            append(statement, position, now);
        } catch (AnchorFailure failure) {
            metrics.failed(failure.kind().name());
            LOG.error("The control log position {} could not be anchored: {}", position, failure.getMessage());
            if (failure.kind() != AnchorFailure.Kind.UNAVAILABLE) {
                // A conflict means that another writer moved the chain: read it again before anything is signed.
                verifiedAt = null;
            }
            if (opening) {
                throw unavailable("The opening could not be anchored");
            }
        }
    }

    private void refuseIfDetected() {
        if (state.sticky()) {
            throw new Problem(
                    ErrorKind.UNAVAILABLE,
                    ROLLBACK,
                    "The anchor shows that this control plane was restored or forked: no lease is given",
                    false);
        }
    }

    private void append(LeaseStatement statement, long position, Instant now) {
        String digest = digestOf(statement.controlHead());
        long next = newest == null ? 1 : newest.commitment().anchorSequence() + 1;
        String previous = newest == null ? HeadCommitment.GENESIS : newest.digest();
        HeadCommitment commitment = new HeadCommitment(
                identity.environment(),
                identity.deployment(),
                next,
                position,
                digest,
                statement.epoch(),
                statement.phase(),
                statement.trustVersion(),
                previous,
                now);
        String signature = signer.sign(commitment.bytes());
        anchor.append(commitment, signature);
        newest = new AnchoredCommitment(commitment, signature);
        highestSeen = next;
        metrics.appended(next);
    }

    private static Problem unavailable(String why) {
        return new Problem(ErrorKind.UNAVAILABLE, UNAVAILABLE, why, true);
    }

    /** The control head of a lease is {@code <sequence>:<digest>}. */
    private static long positionOf(String controlHead) {
        return Long.parseLong(controlHead.substring(0, controlHead.indexOf(':')));
    }

    private static String digestOf(String controlHead) {
        return controlHead.substring(controlHead.indexOf(':') + 1);
    }
}

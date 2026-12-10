package com.ebenyra.platform;

import static com.ebenyra.platform.core.LeaseSource.WATERMARK_REGRESSION;

import com.ebenyra.platform.core.AdmissionMode;
import com.ebenyra.platform.core.ErrorKind;
import com.ebenyra.platform.core.FenceLease;
import com.ebenyra.platform.core.GateView;
import com.ebenyra.platform.core.LeaseSource;
import com.ebenyra.platform.core.LeaseStatement;
import com.ebenyra.platform.core.Problem;
import com.ebenyra.platform.core.ReopeningVerifier;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Holds the verified lease of a service. It asks outside any transaction and fails closed:
 *
 * <ul>
 *   <li>A lease is relied on for the shorter of the time it states and the configured maximum, counted
 *       from the moment the request was sent.
 *   <li>A state that cannot be verified, that is behind what the service knows, or whose opening
 *       cannot be verified, removes the lease at once.
 *   <li>An answer that does not come leaves the lease to run out.
 *   <li>A refusal for a watermark regression removes the lease and latches: no lease of that epoch or
 *       an earlier one is accepted again, whatever answers, and the service is not retried into
 *       acceptance. Only a lease of a later epoch, which a declared restore or a new incident brings,
 *       can be accepted.
 *   <li>The state before the first recovery epoch is accepted only if configured, and never once the
 *       gate, its event table or the configured floor shows epoch 1 or more. An open epoch without a verified opening
 *       is refused.
 * </ul>
 */
public final class FenceMonitor {

    private static final Logger LOG = LoggerFactory.getLogger(FenceMonitor.class);

    private static final Set<String> PHASES =
            Set.of("FENCING", "FENCED", "RESTORING", "REASSERTING", "RECONCILING", "AWAITING_AUTHORIZATION");

    private final FenceProperties properties;
    private final LeaseSource source;
    private final GateView gate;
    private final LongSupplier nanos;
    private final Supplier<String> challenges;

    private volatile FenceLease lease;
    private long highestEpoch;
    /** The highest epoch in which the control plane refused this service for a regression, or -1. */
    private volatile long regressedEpoch = -1;

    public FenceMonitor(
            FenceProperties properties,
            LeaseSource source,
            GateView gate,
            LongSupplier monotonicNanos,
            Supplier<String> challenges) {
        this.properties = properties;
        this.source = source;
        this.gate = gate;
        this.nanos = monotonicNanos;
        this.challenges = challenges;
        // Fails at construction without roots rather than admitting anything.
        properties.policy();
    }

    /** One request and verification. Returns whether a lease was accepted. */
    public synchronized boolean refresh() {
        GateView.State state = gate.read();
        String challenge = challenges.get();
        long sent = nanos.getAsLong();
        LeaseSource.Answer answer;
        try {
            answer = source.request(challenge, state);
        } catch (Problem unanswered) {
            if (WATERMARK_REGRESSION.equals(unanswered.code())) {
                regressedEpoch = Math.max(regressedEpoch, state.epoch());
                lease = null;
                LOG.error(
                        "The control plane refused the lease: the watermark is behind the floor of epoch {}."
                                + " The service stays fenced until a later epoch",
                        state.epoch());
                return false;
            }
            LOG.warn("No lease answer: {}", unanswered.code());
            return false;
        }
        try {
            accept(answer, challenge, state, sent);
            return true;
        } catch (Problem refused) {
            LOG.warn("The state was refused and the lease is removed: {}", refused.code());
            lease = null;
            return false;
        } catch (RuntimeException malformed) {
            // A proof or key that cannot even be parsed is a state that cannot be verified.
            LOG.warn("The state could not be verified and the lease is removed", malformed);
            lease = null;
            return false;
        }
    }

    private void accept(LeaseSource.Answer answer, String challenge, GateView.State state, long sent) {
        LeaseStatement statement = LeaseStatement.verified(
                answer.statement(),
                answer.signature(),
                new LeaseStatement.Expected(
                        properties.environment(),
                        properties.deployment(),
                        properties.service(),
                        challenge,
                        properties.stateKey(),
                        Math.max(properties.epochFloor(), highestEpoch),
                        state.epoch()));
        if (statement.epoch() <= regressedEpoch) {
            throw refused("The service is fenced for a watermark regression in this epoch");
        }
        switch (statement.phase()) {
            case "OPEN" -> ReopeningVerifier.verify(statement, answer.reopening(), properties.policy());
            case "LEGACY" -> requireLegacyAllowed(statement, state);
            default -> {
                if (!PHASES.contains(statement.phase())) {
                    throw refused("The state names a phase that is not known");
                }
            }
        }
        long ttl = Math.min(statement.leaseTtlMillis(), properties.maxLeaseTtl().toMillis());
        highestEpoch = Math.max(highestEpoch, statement.epoch());
        lease = new FenceLease(statement, sent + ttl * 1_000_000L);
        grantedNanos = sent;
        granted = true;
    }

    private void requireLegacyAllowed(LeaseStatement statement, GateView.State state) {
        if (!properties.allowLegacy()
                || statement.epoch() != 0
                || state.epoch() != 0
                || state.highestEventEpoch() != 0
                || properties.epochFloor() != 0
                || highestEpoch != 0) {
            throw refused("The state before the first recovery epoch is not accepted");
        }
    }

    private static Problem refused(String why) {
        return new Problem(ErrorKind.UNAVAILABLE, "RECOVERY_FENCE_UNAVAILABLE", why, true);
    }

    private volatile long grantedNanos;
    private volatile boolean granted;
    private final java.util.List<Consumer<String>> refusals = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Tells a listener, such as the metrics, every time work is refused for the fence. Any number may listen. */
    public void onRefusal(Consumer<String> listener) {
        this.refusals.add(listener);
    }

    /** Counts a refusal that this service gave because of the fence. */
    public void recordRefusal(String reason) {
        refusals.forEach(listener -> listener.accept(reason));
    }

    /**
     * How long ago a lease was last accepted, whether or not it is still valid, so that a control plane
     * that has gone quiet shows as a growing age.
     */
    public OptionalLong leaseAgeNanos() {
        return granted ? OptionalLong.of(nanos.getAsLong() - grantedNanos) : OptionalLong.empty();
    }

    /** The lease, if it is still valid. */
    public Optional<FenceLease> lease() {
        FenceLease held = lease;
        return held != null && held.validAt(nanos.getAsLong()) ? Optional.of(held) : Optional.empty();
    }

    /** Removes the lease, for a service that sees its own gate change. */
    public void fence() {
        lease = null;
    }

    /**
     * The valid lease, if it permits the mode.
     *
     * @throws Problem retryable: no valid lease, or a phase that does not allow the mode
     */
    public FenceLease admit(AdmissionMode mode) {
        FenceLease held = lease().orElseThrow(() -> {
            recordRefusal("RECOVERY_FENCE_UNAVAILABLE");
            return new Problem(
                    ErrorKind.UNAVAILABLE, "RECOVERY_FENCE_UNAVAILABLE", "No valid recovery lease is held", true);
        });
        if (!held.permits(mode)) {
            recordRefusal("RECOVERY_IN_PROGRESS");
            throw new Problem(
                    ErrorKind.UNAVAILABLE, "RECOVERY_IN_PROGRESS", "A recovery is in progress for this work", true);
        }
        return held;
    }
}

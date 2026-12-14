package com.ebenyra.reconciliation.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.reconciliation.domain.Sweep;
import com.ebenyra.reconciliation.domain.SweepOutcome;
import com.ebenyra.reconciliation.domain.SweepStatus;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * The durable record of scheduled sweeps. One sweep runs at a time across every instance, by a row lease with a fencing
 * token and not by an advisory lock, which a failover or a lost connection would release while the work goes on. The
 * clock of the lease is the clock of the database.
 */
public interface Sweeps {

    /**
     * Marks every running sweep whose lease expired as abandoned.
     *
     * @return how many
     */
    int abandonExpired();

    /**
     * Starts a sweep unless one is running. An expired lease is abandoned first.
     *
     * @return the sweep this instance now holds, or empty when another instance holds one
     */
    Optional<Sweep> tryStart(String owner, String scopesDigest, int scopeCount, Duration lease);

    /** @return whether this instance still holds the sweep; a false answer means that it must stop and write nothing */
    boolean renew(Sweep sweep, Duration lease);

    /**
     * Appends the outcome of one attempt-series of a scope. Only the holder of a running sweep can.
     *
     * @return whether it was recorded
     */
    boolean recordScope(Sweep sweep, Scope scope, int attempts, SweepOutcome outcome, UUID runId, String detail);

    /** @return whether the sweep was finished by its holder; false when it no longer was the holder */
    boolean finish(Sweep sweep, SweepStatus status);
}

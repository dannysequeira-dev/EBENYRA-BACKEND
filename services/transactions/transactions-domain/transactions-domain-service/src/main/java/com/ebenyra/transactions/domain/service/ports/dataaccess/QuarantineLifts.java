package com.ebenyra.transactions.domain.service.ports.dataaccess;

import com.ebenyra.transactions.domain.core.entities.QuarantineLift;
import java.util.Optional;

/** The lifts of quarantines. A lift is only added, never changed or removed. */
public interface QuarantineLifts {

    Optional<QuarantineLift> find(String findingId);

    /** When the lift was recorded: a repeated request is judged at that time, not at the time of the repetition. */
    Optional<java.time.Instant> recordedAt(String findingId);

    /**
     * Adds the lift, which the database proves again before it accepts it.
     *
     * @return false when the same lift is already recorded
     * @throws com.ebenyra.common.domain.exceptions.Problem {@code LIFT_CONFLICT} when the quarantine was lifted otherwise
     */
    boolean add(QuarantineLift lift);
}

package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.InstructionStore;
import com.ebenyra.tradingoperations.application.port.LockStore;
import com.ebenyra.tradingoperations.application.port.MarketDefinitions;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.Lock;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/** A trader's locks against following. */
public class LockService {

    private final LockStore locks;
    private final InstructionStore instructions;
    private final MarketDefinitions definitions;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final Duration longest;

    public LockService(
            LockStore locks,
            InstructionStore instructions,
            MarketDefinitions definitions,
            UnitOfWork transaction,
            Clock clock,
            Duration longest) {
        this.locks = locks;
        this.instructions = instructions;
        this.definitions = definitions;
        this.transaction = transaction;
        this.clock = clock;
        this.longest = longest;
    }

    public record Command(
            Scope scope,
            String actor,
            UUID profileId,
            UUID marketId,
            boolean locked,
            Long durationSeconds,
            long expectedRevision,
            String reason,
            Attribution originator) {
        /** A command of a workload, which no person is behind. */
        public Command(
                Scope scope,
                String actor,
                UUID profileId,
                UUID marketId,
                boolean locked,
                Long durationSeconds,
                long expectedRevision,
                String reason) {
            this(scope, actor, profileId, marketId, locked, durationSeconds, expectedRevision, reason, null);
        }
    }

    /**
     * @param inFlightInstructionId an instruction of the event that was in flight when the lock was written. A followed
     *     one that the publication owner was already asked about can still be applied.
     */
    public record Changed(Lock lock, UUID inFlightInstructionId) {}

    public Changed change(Command command) {
        if (command.profileId() == null || command.marketId() == null) {
            throw invalid("A lock names a profile and a market");
        }
        String reason = command.reason();
        if (reason == null || reason.isBlank() || reason.length() > 500 || reason.indexOf(0) >= 0) {
            throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
        }
        Long seconds = command.durationSeconds();
        if (command.locked() && (seconds == null || seconds < 1 || seconds > longest.toSeconds())) {
            throw invalid("A lock lasts between 1 and " + longest.toSeconds() + " seconds");
        }
        UUID eventId = definitions
                .find(command.scope(), command.marketId())
                .orElseThrow(Problem::notFound)
                .eventId();
        return transaction.call(() -> {
            UUID inFlight = instructions
                    .control(command.scope(), command.profileId(), eventId)
                    .activeInstructionId();
            var latest = locks.latest(command.scope(), command.profileId(), command.marketId());
            long revision = latest.map(Lock::revision).orElse(0L);
            if (revision != command.expectedRevision()) {
                throw Problem.conflict("STALE_VERSION", "The lock is at revision " + revision);
            }
            Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
            if (!command.locked() && latest.filter(lock -> lock.holds(now)).isEmpty()) {
                throw Problem.conflict("NOT_LOCKED", "The market is not locked");
            }
            Lock next = new Lock(
                    command.profileId(),
                    eventId,
                    command.marketId(),
                    revision + 1,
                    command.locked(),
                    command.locked() ? now.plusSeconds(seconds) : null,
                    command.actor(),
                    reason,
                    now);
            locks.add(command.scope(), next, command.originator());
            return new Changed(next, inFlight);
        });
    }

    public Lock current(Scope scope, UUID profileId, UUID marketId) {
        return transaction.readOnly(
                () -> locks.latest(scope, profileId, marketId).orElseThrow(Problem::notFound));
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_REQUEST", message);
    }
}

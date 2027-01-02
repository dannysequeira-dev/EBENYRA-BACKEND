package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.InstructionFacts;
import com.ebenyra.tradingoperations.application.port.SuspensionStore;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.Suspension;
import java.util.Optional;
import java.util.UUID;

/** Suspends or lifts a market of a profile, against the version that the trader saw. */
public class SuspensionService {

    private final SuspensionStore store;
    private final InstructionFacts facts;
    private final UnitOfWork transaction;

    public SuspensionService(SuspensionStore store, InstructionFacts facts, UnitOfWork transaction) {
        this.store = store;
        this.facts = facts;
        this.transaction = transaction;
    }

    public record Command(
            Scope scope,
            String actor,
            UUID profileId,
            UUID marketId,
            boolean suspended,
            long expectedVersion,
            String reason,
            Attribution originator) {
        /** A command of a workload, which no person is behind. */
        public Command(
                Scope scope,
                String actor,
                UUID profileId,
                UUID marketId,
                boolean suspended,
                long expectedVersion,
                String reason) {
            this(scope, actor, profileId, marketId, suspended, expectedVersion, reason, null);
        }
    }

    public Suspension current(Scope scope, UUID profileId, UUID marketId) {
        return transaction
                .readOnly(() -> store.find(scope, profileId, marketId))
                .orElseGet(() -> new Suspension(profileId, marketId, 0, false));
    }

    public Suspension change(Command command) {
        if (command.profileId() == null || command.marketId() == null || command.expectedVersion() < 0) {
            throw Problem.invalid("INVALID_REQUEST", "Profile, market and the expected version are required");
        }
        if (command.reason() == null
                || command.reason().isBlank()
                || command.reason().length() > 500
                || command.reason().indexOf(0) >= 0) {
            throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
        }
        Suspension next = new Suspension(
                command.profileId(), command.marketId(), command.expectedVersion() + 1, command.suspended());
        return transaction.call(() -> {
            if (store.advance(command.scope(), next)) {
                store.history(command.scope(), next, command.actor(), command.reason(), command.originator());
                facts.suspensionChanged(command.scope(), next, command.actor(), command.reason());
                return next;
            }
            // A repeat of the change that is already in force answers it again.
            var person = command.originator();
            return store.find(command.scope(), next.profileId(), next.marketId())
                    .filter(next::equals)
                    .filter(held -> person == null
                            || store.changedBy(command.scope(), held).equals(Optional.of(person.subject())))
                    .orElseThrow(() -> Problem.conflict("VERSION_CONFLICT", "The suspension has another version"));
        });
    }
}

package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.port.Journal;
import java.util.List;

/** The facts of S02 in commit order, for authenticated readers. Nothing relays them (ADR-028 stays as it is). */
public class FactFeed {

    private static final int PAGE = 500;

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final Journal journal;

    public FactFeed(UnitOfWork transaction, EpochGate epochs, Journal journal) {
        this.transaction = transaction;
        this.epochs = epochs;
        this.journal = journal;
    }

    public record Page(long epoch, int schemaVersion, List<Journal.Stored> facts) {
        public Page {
            facts = List.copyOf(facts);
        }
    }

    /** @param epoch of the position of the reader; null on the first read, at position 0 */
    public Page read(Long epoch, long after) {
        epochs.requireOpen();
        return transaction.readOnly(() -> {
            long current = journal.epochs().security();
            if (after < 0 || (epoch == null ? after != 0 : epoch != current)) {
                throw Problem.conflict("POSITION_EXPIRED", "The position is of another epoch; start at 0");
            }
            // A head behind the reader means lost facts, which an empty page would hide.
            if (after > journal.factHead()) {
                throw Problem.conflict("POSITION_AHEAD", "The position is beyond the last fact of this epoch");
            }
            return new Page(current, 1, journal.factsAfter(after, PAGE));
        });
    }
}

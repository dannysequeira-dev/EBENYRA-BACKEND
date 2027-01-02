package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.identity.application.port.ContextSigner;
import com.ebenyra.identity.application.port.Journal;
import java.time.Clock;
import java.util.List;
import java.util.Map;

/** The public keys with the present epoch and time of S02, which verifiers anchor to (F012-07). */
public class KeyPublication {

    /** @param time milliseconds since the epoch of the clock of S02 */
    public record KeySet(long epoch, long time, List<Map<String, Object>> keys) {
        public KeySet {
            keys = List.copyOf(keys);
        }
    }

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final Journal journal;
    private final ContextSigner signer;
    private final Clock clock;

    public KeyPublication(
            UnitOfWork transaction, EpochGate epochs, Journal journal, ContextSigner signer, Clock clock) {
        this.transaction = transaction;
        this.epochs = epochs;
        this.journal = journal;
        this.signer = signer;
        this.clock = clock;
    }

    public KeySet read() {
        epochs.requireOpen();
        long epoch = transaction.readOnly(() -> journal.epochs().security());
        return new KeySet(epoch, clock.instant().toEpochMilli(), signer.publicKeys());
    }
}

package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.identity.application.port.Journal;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The security epoch of S02 (ADR-032). A stored epoch that is unreadable or below the configured floor keeps the
 * service closed. A new epoch trusts nothing that was restored: sessions end, tokens and known browsers are removed and
 * active subjects are held until what only they know has been renewed. Until what S01 holds of the time after the
 * backup is imported, the new epoch admits nothing but its status and that import.
 */
public class EpochGate {

    private static final Logger LOG = LoggerFactory.getLogger(EpochGate.class);

    public record Status(boolean closed, long stored, long floor, boolean importPending) {}

    private final UnitOfWork transaction;
    private final Journal journal;
    private final Subjects subjects;
    private final Sessions sessions;
    private final Clock clock;
    private final long floor;

    public EpochGate(
            UnitOfWork transaction, Journal journal, Subjects subjects, Sessions sessions, Clock clock, long floor) {
        this.transaction = transaction;
        this.journal = journal;
        this.subjects = subjects;
        this.sessions = sessions;
        this.clock = clock;
        this.floor = floor;
    }

    public Status status() {
        Journal.Epochs epochs = stored();
        if (closed(epochs)) {
            return new Status(true, epochs.security(), floor, false);
        }
        openForImport();
        return new Status(false, epochs.security(), floor, epochs.imported() < epochs.security());
    }

    /** Refuses in closed mode, opens a new epoch first, and refuses until its import is recorded. */
    public void requireOpen() {
        Journal.Epochs epochs = openForImport();
        if (epochs.imported() < epochs.security()) {
            throw Refusals.importPending();
        }
    }

    /** As {@link #requireOpen()}, but also while the import is pending: for the status and the import only. */
    Journal.Epochs openForImport() {
        Journal.Epochs epochs = stored();
        if (closed(epochs)) {
            throw Refusals.closed();
        }
        if (epochs.opened() < epochs.security()) {
            open();
            return stored();
        }
        return epochs;
    }

    /** The epoch of the open writing transaction, held until it ends. */
    long admit() {
        Journal.Epochs epochs = journal.lockEpochs();
        if (closed(epochs) || epochs.opened() < epochs.security()) {
            throw Refusals.closed();
        }
        if (epochs.imported() < epochs.security()) {
            throw Refusals.importPending();
        }
        return epochs.security();
    }

    private boolean closed(Journal.Epochs epochs) {
        return epochs.security() < floor || epochs.opened() > epochs.security();
    }

    private Journal.Epochs stored() {
        try {
            return transaction.readOnly(journal::epochs);
        } catch (RuntimeException unreadable) {
            LOG.error("The security epoch cannot be read: closed");
            return new Journal.Epochs(-1, 0, 0, 0);
        }
    }

    private void open() {
        transaction.run(() -> {
            Journal.Epochs epochs = journal.lockEpochsForOpening();
            if (epochs.opened() >= epochs.security()) {
                return;
            }
            var now = clock.instant();
            int held = subjects.distrustAll();
            int ended = sessions.endEverything("NEW_EPOCH", now);
            sessions.forgetEveryDevice();
            journal.audit(new Journal.Audit(
                    "SYSTEM",
                    null,
                    "identity",
                    null,
                    null,
                    "epoch.open",
                    true,
                    "subjects=" + held + " sessions=" + ended,
                    epochs.security(),
                    null,
                    null,
                    now));
            journal.opened(epochs.security());
            LOG.warn("Security epoch {} opened; {} subjects are held", epochs.security(), held);
        });
    }
}

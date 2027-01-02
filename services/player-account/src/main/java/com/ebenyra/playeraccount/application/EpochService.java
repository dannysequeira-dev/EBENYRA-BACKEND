package com.ebenyra.playeraccount.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.playeraccount.application.port.TransactionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The security epoch (ADR-032). A stored epoch that is missing, unreadable, below the configured floor or behind the
 * one that was opened keeps the service closed. Accounts of an earlier epoch are on hold until their book is released.
 */
public class EpochService {

    private static final Logger LOG = LoggerFactory.getLogger(EpochService.class);

    public record Status(boolean closed, long stored, long floor) {}

    private final UnitOfWork transaction;
    private final TransactionContext context;
    private final long floor;

    public EpochService(UnitOfWork transaction, TransactionContext context, long floor) {
        this.transaction = transaction;
        this.context = context;
        this.floor = floor;
    }

    /** The current epoch, after opening it if it is new. Refuses in closed mode. */
    public long requireOpen() {
        TransactionContext.Epochs epochs = stored();
        if (closed(epochs)) {
            throw closedMode();
        }
        if (epochs.opened() < epochs.security()) {
            transaction.run(() -> {
                TransactionContext.Epochs held = context.lockEpochs();
                if (held.opened() < held.security()) {
                    context.opened(held.security());
                    LOG.warn("Security epoch {} opened; every account of an earlier one is on hold", held.security());
                }
            });
        }
        return epochs.security();
    }

    /** The epoch of the open writing transaction, held until it ends. */
    long admit() {
        TransactionContext.Epochs epochs = context.lockEpochs();
        if (closed(epochs) || epochs.opened() < epochs.security()) {
            throw closedMode();
        }
        return epochs.security();
    }

    public Status status() {
        TransactionContext.Epochs epochs = stored();
        return new Status(closed(epochs), epochs.security(), floor);
    }

    private boolean closed(TransactionContext.Epochs epochs) {
        return epochs.security() < floor || epochs.opened() > epochs.security();
    }

    private TransactionContext.Epochs stored() {
        try {
            return transaction.readOnly(context::epochs);
        } catch (RuntimeException unreadable) {
            LOG.error("The security epoch cannot be read: closed");
            return new TransactionContext.Epochs(-1, 0);
        }
    }

    private static Problem closedMode() {
        return new Problem(ErrorKind.UNAVAILABLE, "CLOSED_MODE", "The service is closed for recovery", false);
    }
}

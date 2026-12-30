package com.ebenyra.tenancypolicy.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.tenancypolicy.application.port.Journal;
import com.ebenyra.tenancypolicy.application.port.Organization;
import com.ebenyra.tenancypolicy.application.port.Records;
import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import com.ebenyra.tenancypolicy.domain.Canonical;
import com.ebenyra.tenancypolicy.domain.DomainBinding;
import com.ebenyra.tenancypolicy.domain.DomainState;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The security epoch (ADR-032). A stored epoch that is missing, unreadable or below the configured floor keeps the
 * service closed. A new epoch first appends the whole state to the directory and trusts nothing that was restored.
 */
public class EpochService {

    private static final Logger LOG = LoggerFactory.getLogger(EpochService.class);

    public record Status(boolean closed, long stored, long floor, long failingDomains) {}

    private final UnitOfWork transaction;
    private final TransactionContext context;
    private final Journal journal;
    private final Organization organization;
    private final Records records;
    private final DirectoryWriter directory;
    private final long floor;

    public EpochService(
            UnitOfWork transaction,
            TransactionContext context,
            Journal journal,
            Organization organization,
            Records records,
            DirectoryWriter directory,
            long floor) {
        this.transaction = transaction;
        this.context = context;
        this.journal = journal;
        this.organization = organization;
        this.records = records;
        this.directory = directory;
        this.floor = floor;
    }

    /** The current epoch, after opening it if it is new. Refuses in closed mode. */
    public long requireOpen() {
        TransactionContext.Epochs epochs = stored();
        if (closed(epochs)) {
            throw closedMode();
        }
        if (epochs.directory() < epochs.security()) {
            open();
        }
        return epochs.security();
    }

    /**
     * The epoch of the open writing transaction, held until it ends: every check and record of the command uses it.
     * Refuses in closed mode, and starts over when a new epoch has still to be opened.
     */
    long admit() {
        TransactionContext.Epochs epochs = context.lockEpochs();
        if (closed(epochs)) {
            throw closedMode();
        }
        if (epochs.directory() < epochs.security()) {
            throw new StartOver();
        }
        return epochs.security();
    }

    private static Problem closedMode() {
        return new Problem(ErrorKind.UNAVAILABLE, "CLOSED_MODE", "The service is closed for recovery", false);
    }

    public Status status() {
        TransactionContext.Epochs epochs = stored();
        if (closed(epochs)) {
            return new Status(true, epochs.security(), floor, 0);
        }
        requireOpen();
        long failing = transaction.snapshot(() -> {
            context.platform();
            return records.failingDomains();
        });
        return new Status(false, epochs.security(), floor, failing);
    }

    private boolean closed(TransactionContext.Epochs epochs) {
        // A directory ahead of the stored epoch means that the epoch itself was lost.
        return epochs.security() < floor || epochs.directory() > epochs.security();
    }

    private TransactionContext.Epochs stored() {
        try {
            return transaction.readOnly(context::epochs);
        } catch (RuntimeException unreadable) {
            LOG.error("The security epoch cannot be read: closed");
            return new TransactionContext.Epochs(-1, 0);
        }
    }

    private void open() {
        transaction.run(() -> {
            context.allowWholeStateRewrite();
            context.platform();
            long epoch = context.lockEpochs().security();
            // The order of every command: host bindings before the head of the directory.
            List<DomainBinding> proven = new ArrayList<>();
            for (Records.Owned owned : records.domains()) {
                DomainBinding binding =
                        organization.lockDomain(owned.tenantId(), owned.id()).orElseThrow();
                if (binding.state() == DomainState.VERIFIED || binding.state() == DomainState.FAILING) {
                    proven.add(binding);
                }
            }
            Journal.Head head = journal.lockHead();
            if (head.epoch() >= epoch) {
                return;
            }
            journal.startEpoch(epoch, Canonical.origin(epoch));
            proven.forEach(binding -> organization.save(binding.unproven()));
            records.tenants().forEach(directory::tenant);
            records.operators().forEach(owned -> directory.operator(owned.tenantId(), owned.id()));
            records.brands().forEach(owned -> directory.brand(owned.tenantId(), owned.id()));
            records.domains().forEach(owned -> directory.domain(owned.tenantId(), owned.id()));
            directory.books(records.books(), true);
            LOG.warn("Security epoch {} opened; every tenant and book of an earlier one waits for confirmation", epoch);
        });
    }
}

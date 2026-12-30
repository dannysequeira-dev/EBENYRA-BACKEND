package com.ebenyra.tenancypolicy.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.tenancypolicy.application.port.Journal;
import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** One command is one local transaction: receipt, change, facts, directory and audit record commit together. */
public class Commands {

    private static final int ATTEMPTS = 3;

    private final UnitOfWork transaction;
    private final TransactionContext context;
    private final Journal journal;
    private final EpochService epochs;

    public Commands(UnitOfWork transaction, TransactionContext context, Journal journal, EpochService epochs) {
        this.transaction = transaction;
        this.context = context;
        this.journal = journal;
        this.epochs = epochs;
    }

    /**
     * @param tenantId null for a command of the platform
     * @param fields everything that the command says, operation first: another payload under the key is a conflict
     */
    Answer run(Command command, UUID tenantId, List<?> fields, Supplier<Answer> change) {
        String scope = tenantId == null ? "platform" : tenantId.toString();
        List<Object> hashed = new ArrayList<>(fields);
        hashed.add(command.actor().name());
        hashed.add(command.reason());
        String hash = RequestHash.of(hashed.toArray());
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            try {
                // Opens a new epoch in a transaction of its own; the command then holds it.
                epochs.requireOpen();
                return transaction.call(() -> {
                    enter(tenantId);
                    epochs.admit();
                    var earlier = journal.claim(scope, tenantId, command.idempotencyKey(), hash);
                    if (earlier.isPresent()) {
                        return new Answer(earlier.get().pending(), earlier.get().body());
                    }
                    Answer answer = change.get();
                    journal.complete(
                            scope, command.idempotencyKey(), new Journal.Stored(answer.pending(), answer.body()));
                    journal.audit(
                            tenantId,
                            command.actor().name(),
                            String.valueOf(fields.getFirst()),
                            command.reason(),
                            answer.body());
                    return answer;
                });
            } catch (StartOver again) {
                // Read again under new locks.
            }
        }
        throw new Problem(ErrorKind.UNAVAILABLE, "UNAVAILABLE", "The organization is changing; try again", true);
    }

    /** A read with the visibility of one tenant, or of the platform when there is none. */
    <T> T read(UUID tenantId, Supplier<T> work) {
        epochs.requireOpen();
        return transaction.snapshot(() -> {
            enter(tenantId);
            return work.get();
        });
    }

    private void enter(UUID tenantId) {
        if (tenantId == null) {
            context.platform();
        } else {
            context.tenant(tenantId);
        }
    }
}

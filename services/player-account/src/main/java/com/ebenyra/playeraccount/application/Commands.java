package com.ebenyra.playeraccount.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.playeraccount.application.port.IdentityWitness;
import com.ebenyra.playeraccount.application.port.Journal;
import com.ebenyra.playeraccount.application.port.TransactionContext;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * One command is one local transaction: receipt, change, history, fact and audit record commit together. The order of
 * locks is: epoch, receipt, change, subject guard, accounts by identifier, book number, fact head. Every question of
 * another service is asked before it.
 */
public class Commands {

    private final UnitOfWork transaction;
    private final TransactionContext context;
    private final Journal journal;
    private final EpochService epochs;
    private final IdentityWitness witness;

    public Commands(
            UnitOfWork transaction,
            TransactionContext context,
            Journal journal,
            EpochService epochs,
            IdentityWitness witness) {
        this.transaction = transaction;
        this.context = context;
        this.journal = journal;
        this.epochs = epochs;
        this.witness = witness;
    }

    /** @param fields everything that the command says, operation first: another payload under the key is a conflict */
    Answer run(Command command, UUID tenantId, List<?> fields, Supplier<Answer> change) {
        List<Object> hashed = new ArrayList<>(fields);
        hashed.add(command.actor().name());
        hashed.add(command.reason());
        String hash = RequestHash.of(hashed.toArray());
        // A key is one caller's in one book: nobody else's command answers it or is refused by it.
        String scope =
                tenantId + "|" + command.actor().name() + "|" + command.actor().bookId();
        epochs.requireOpen();
        return transaction.call(() -> {
            context.tenant(tenantId);
            epochs.admit();
            WitnessService.requireNoAlarm(witness);
            var earlier = journal.claim(scope, tenantId, command.idempotencyKey(), hash);
            if (earlier.isPresent()) {
                return new Answer(earlier.get().pending(), earlier.get().body());
            }
            Answer answer = change.get();
            journal.complete(scope, command.idempotencyKey(), new Journal.Stored(answer.pending(), answer.body()));
            journal.audit(
                    tenantId,
                    command.actor(),
                    String.valueOf(fields.getFirst()),
                    command.reason(),
                    answer.pending() ? "REQUESTED" : "DONE");
            return answer;
        });
    }

    /** A write without a receipt, for what has to be answered again each time or recorded after a failure. */
    <T> T unreceipted(UUID tenantId, Supplier<T> work) {
        epochs.requireOpen();
        return transaction.call(() -> {
            context.tenant(tenantId);
            epochs.admit();
            WitnessService.requireNoAlarm(witness);
            return work.get();
        });
    }

    /** A read of one snapshot with the visibility of one tenant. */
    <T> T read(UUID tenantId, Supplier<T> work) {
        epochs.requireOpen();
        return transaction.snapshot(() -> {
            context.tenant(tenantId);
            WitnessService.requireNoAlarm(witness);
            return work.get();
        });
    }
}

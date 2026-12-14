package com.ebenyra.wallet.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.application.port.StoredReceipts;
import com.ebenyra.wallet.application.port.WalletHistory;
import com.ebenyra.wallet.application.port.WalletRepository;
import com.ebenyra.wallet.domain.Movement;
import com.ebenyra.wallet.domain.Wallet;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

/** The queries on wallets. */
public class WalletQueryService {

    private final WalletRepository wallets;
    private final WalletHistory history;
    private final StoredReceipts receipts;
    private final UnitOfWork transaction;
    private final Clock clock;

    public WalletQueryService(
            WalletRepository wallets,
            WalletHistory history,
            StoredReceipts receipts,
            UnitOfWork transaction,
            Clock clock) {
        this.wallets = wallets;
        this.history = history;
        this.receipts = receipts;
        this.transaction = transaction;
        this.clock = clock;
    }

    public WalletView get(Scope scope, UUID walletId) {
        return transaction.readOnly(() -> WalletViews.of(required(scope, walletId), clock));
    }

    public List<UUID> list(Scope scope, UUID after, int limit) {
        return transaction.readOnly(() -> history.walletIds(scope, after, limit));
    }

    /** One snapshot, so that the holds belong to the version they are reported with. */
    public WalletHolds holds(Scope scope, UUID walletId) {
        return transaction.snapshot(() -> {
            Wallet wallet = required(scope, walletId);
            return new WalletHolds(
                    walletId,
                    wallet.version(),
                    history.holds(walletId, wallet.currency()).stream()
                            .map(hold -> new WalletHolds.Hold(
                                    hold.id(),
                                    hold.amount().toAmountString(),
                                    hold.state().name(),
                                    hold.decidedBy()))
                            .toList());
        });
    }

    /** One snapshot, so that the balances and the movements describe the same instant. */
    public WalletAudit audit(Scope scope, UUID walletId, UUID after, int limit) {
        return transaction.snapshot(() -> {
            Wallet wallet = required(scope, walletId);
            // One movement more than asked tells whether another page exists.
            List<Movement> found = history.permanentMovements(walletId, wallet.currency(), after, limit + 1);
            UUID next = found.size() > limit ? found.get(limit - 1).id() : null;
            return new WalletAudit(
                    walletId,
                    wallet.currency().code(),
                    wallet.balance().available().toAmountString(),
                    wallet.balance().held().toAmountString(),
                    wallet.version(),
                    wallet.status().name(),
                    found.stream()
                            .limit(limit)
                            .map(movement -> new WalletAudit.Movement(
                                    movement.kind().name(),
                                    movement.amount().toAmountString(),
                                    movement.operationId(),
                                    movement.journalId()))
                            .toList(),
                    next);
        });
    }

    /** One snapshot of the freeze and of every operation that touched the wallet. */
    public WalletRecoveryEvidence recoveryEvidence(Scope scope, UUID walletId) {
        return transaction.snapshot(() -> {
            Wallet wallet = required(scope, walletId);
            return new WalletRecoveryEvidence(
                    walletId,
                    wallet.version(),
                    wallet.status().name(),
                    wallet.freezeSequence(),
                    history.operationEffects(scope, walletId));
        });
    }

    /**
     * Read only: the receipt that a command key holds, when it was recorded for the named operation, intent
     * and wallet. It writes nothing, in every recovery phase.
     */
    public OwnerReceipt receipt(Scope scope, UUID walletId, String commandKey, UUID operationId, String intentHash) {
        return transaction.snapshot(() -> {
            StoredReceipts.Stored stored = receipts.find(scope, commandKey).orElseThrow(Problem::notFound);
            if (stored.operationId() == null) {
                return new OwnerReceipt(commandKey, OwnerReceipt.Identity.UNRECORDED, null, null, null);
            }
            boolean same = stored.operationId().equals(operationId)
                    && stored.intentHash().equals(intentHash)
                    && walletId.equals(stored.walletId());
            return new OwnerReceipt(
                    commandKey,
                    same ? OwnerReceipt.Identity.MATCH : OwnerReceipt.Identity.MISMATCH,
                    stored.operationId(),
                    stored.intentHash(),
                    same ? receiptOf(stored) : null);
        });
    }

    private static CommandResult receiptOf(StoredReceipts.Stored stored) {
        return new CommandResult(
                CommandResult.Status.valueOf(stored.status()),
                stored.reason(),
                stored.walletId(),
                stored.movementId(),
                stored.available(),
                stored.held(),
                stored.currency(),
                stored.walletVersion());
    }

    private Wallet required(Scope scope, UUID walletId) {
        return wallets.find(scope, walletId).orElseThrow(Problem::notFound);
    }
}

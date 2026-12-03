package com.ebenyra.wallet.application;

import com.ebenyra.platform.core.Problem;
import com.ebenyra.platform.core.Scope;
import com.ebenyra.platform.core.UnitOfWork;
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
    private final UnitOfWork transaction;
    private final Clock clock;

    public WalletQueryService(WalletRepository wallets, WalletHistory history, UnitOfWork transaction, Clock clock) {
        this.wallets = wallets;
        this.history = history;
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

    private Wallet required(Scope scope, UUID walletId) {
        return wallets.find(scope, walletId).orElseThrow(Problem::notFound);
    }
}

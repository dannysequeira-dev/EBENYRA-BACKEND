package com.ebenyra.wallet.application;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.application.port.WalletEventPublisher;
import com.ebenyra.wallet.application.port.WalletRepository;
import com.ebenyra.wallet.domain.Reason;
import com.ebenyra.wallet.domain.ReleaseRequest;
import com.ebenyra.wallet.domain.StatusChange;
import com.ebenyra.wallet.domain.Wallet;
import java.util.UUID;

/**
 * Releases a frozen wallet: requested by one credential, approved by another. If the drift remains,
 * the next reconciliation run freezes the wallet again. No credential holds these permissions in the
 * shipped configuration, because the evidence policy and staff identity (S02, S32) are not decided.
 */
public class FreezeReleaseService {

    private final WalletRepository wallets;
    private final WalletEventPublisher events;
    private final UnitOfWork transaction;

    public FreezeReleaseService(WalletRepository wallets, WalletEventPublisher events, UnitOfWork transaction) {
        this.wallets = wallets;
        this.events = events;
        this.transaction = transaction;
    }

    public UUID request(Actor actor, Scope scope, UUID walletId, String statedReason) {
        actor.require(WalletPermissions.RELEASE_REQUEST);
        Reason reason = new Reason(statedReason);
        return transaction.admittedCall(AdmissionMode.REGULAR, () -> {
            Wallet wallet = locked(scope, walletId);
            ReleaseRequest request = wallet.requestRelease(UUID.randomUUID(), actor.name());
            if (!wallets.addReleaseRequest(scope, walletId, request, reason)) {
                throw Problem.conflict("RELEASE_ALREADY_REQUESTED", "This freeze already has a request");
            }
            return request.id();
        });
    }

    public void approve(Actor actor, Scope scope, UUID walletId, UUID requestId) {
        actor.require(WalletPermissions.RELEASE_APPROVE);
        transaction.admittedRun(AdmissionMode.REGULAR, () -> {
            Wallet wallet = locked(scope, walletId);
            wallet.requireFrozen();
            ReleaseRequest request = wallets.findPendingRelease(requestId, walletId, wallet.freezeSequence())
                    .orElseThrow(() -> Problem.conflict(
                            "RELEASE_REQUEST_NOT_PENDING", "No pending request matches the current freeze"));
            StatusChange change = wallet.approveRelease(request, actor.name());
            wallets.save(change);
            events.publish(scope, change.after(), change.event());
        });
    }

    /** Locks the wallet, so that a concurrent freeze and a release cannot interleave. */
    private Wallet locked(Scope scope, UUID walletId) {
        return wallets.lock(scope, walletId).orElseThrow(Problem::notFound);
    }
}

package com.ebenyra.wallet.domain.service.ports.dataaccess;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.domain.core.entities.BalanceChange;
import com.ebenyra.wallet.domain.core.entities.Hold;
import com.ebenyra.wallet.domain.core.entities.StatusChange;
import com.ebenyra.wallet.domain.core.entities.Wallet;
import com.ebenyra.wallet.domain.core.valueobjects.Reason;
import com.ebenyra.wallet.domain.core.valueobjects.ReleaseRequest;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence of the {@link Wallet} aggregate. It writes only what a decision of the wallet says,
 * each fact explicitly: the database accepts one change of a wallet per transaction and checks at
 * commit that movements explain it. Every write needs the lock taken by {@link #lock}, and fails if
 * the stored version is not the one the decision started from.
 */
public interface WalletRepository {

    /** Opens an empty wallet unless the player already has one in the currency; returns its id. */
    UUID openIfAbsent(Scope scope, UUID playerRef, CurrencyUnit currency);

    Optional<Wallet> find(Scope scope, UUID walletId);

    /** Reads the wallet under a lock held to the end of the transaction. */
    Optional<Wallet> lock(Scope scope, UUID walletId);

    Optional<Hold> findHold(Scope scope, Wallet wallet, UUID holdId);

    /**
     * Records that the operation decides the hold. The wallet must have allowed it under its lock;
     * repeating it for the same operation changes nothing.
     */
    void decide(Scope scope, UUID holdId, UUID operationId);

    /** False, with nothing else written, when the identifier of a new hold is already used. */
    boolean save(Scope scope, BalanceChange change);

    void save(StatusChange change);

    /** False when the freeze already has a request. */
    boolean addReleaseRequest(Scope scope, UUID walletId, ReleaseRequest request, Reason reason);

    /** A request of the wallet's given freeze that nobody has approved. */
    Optional<ReleaseRequest> findPendingRelease(UUID requestId, UUID walletId, long freezeSequence);
}

package com.ebenyra.reconciliation.application.port;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.reconciliation.domain.JournalFact;
import com.ebenyra.reconciliation.domain.RecordedOperation;
import com.ebenyra.reconciliation.domain.WalletEvidence;
import java.util.List;
import java.util.UUID;

/** What only a recovery run reads from the three owners. Missing evidence is a failure, never an answer. */
public interface RecoverySources {

    /**
     * Transactions: every wallet that it records an operation for. A recovery run must examine them all, even
     * those that the Wallet no longer lists, because a restored Wallet may have forgotten a wallet that others
     * still depend on.
     */
    List<UUID> recordedWallets(Scope scope);

    /** Transactions: every operation of the wallet with its fingerprint and recorded steps. */
    List<RecordedOperation> recordedOperations(Scope scope, UUID walletId);

    /** Wallet: its freeze and every operation that has an effect on it, in one snapshot. */
    WalletEvidence walletEvidence(Scope scope, UUID walletId);

    /** Ledger: the identity of every journal that moved the wallet's liability. */
    List<JournalFact> journalFacts(Scope scope, UUID walletId, CurrencyUnit currency);
}

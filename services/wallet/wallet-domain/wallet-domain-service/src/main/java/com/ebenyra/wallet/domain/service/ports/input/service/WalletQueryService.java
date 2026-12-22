package com.ebenyra.wallet.domain.service.ports.input.service;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.domain.service.dto.response.OwnerReceipt;
import com.ebenyra.wallet.domain.service.dto.response.WalletAudit;
import com.ebenyra.wallet.domain.service.dto.response.WalletHolds;
import com.ebenyra.wallet.domain.service.dto.response.WalletRecoveryEvidence;
import com.ebenyra.wallet.domain.service.dto.response.WalletView;
import java.util.List;
import java.util.UUID;

/** The queries on wallets. */
public interface WalletQueryService {

    WalletView get(Scope scope, UUID walletId);

    List<UUID> list(Scope scope, UUID after, int limit);

    /** One snapshot, so that the holds belong to the version they are reported with. */
    WalletHolds holds(Scope scope, UUID walletId);

    /** One snapshot, so that the balances and the movements describe the same instant. */
    WalletAudit audit(Scope scope, UUID walletId, UUID after, int limit);

    /** One snapshot of the freeze and of every operation that touched the wallet. */
    WalletRecoveryEvidence recoveryEvidence(Scope scope, UUID walletId);

    /**
     * Read only: the receipt that a command key holds, when it was recorded for the named operation, intent
     * and wallet. It writes nothing, in every recovery phase.
     */
    OwnerReceipt receipt(Scope scope, UUID walletId, String commandKey, UUID operationId, String intentHash);
}

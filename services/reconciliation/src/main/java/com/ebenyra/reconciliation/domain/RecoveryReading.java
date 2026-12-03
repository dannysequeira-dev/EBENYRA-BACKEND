package com.ebenyra.reconciliation.domain;

import java.util.List;

/**
 * Everything that a recovery run reads about one wallet. The operations of Transactions are read twice:
 * before the owners, because a receipt is written only after the owner committed, and after them,
 * because an operation is written before any of its effects.
 *
 * @param recordedFreezeSequence the highest freeze sequence that this service saw the Wallet confirm
 */
public record RecoveryReading(
        List<RecordedOperation> recordedBefore,
        List<RecordedOperation> recordedAfter,
        WalletEvidence wallet,
        List<JournalFact> journals,
        WalletHolds holds,
        Obligations obligations,
        long recordedFreezeSequence) {

    public RecoveryReading {
        recordedBefore = List.copyOf(recordedBefore);
        recordedAfter = List.copyOf(recordedAfter);
        journals = List.copyOf(journals);
    }
}

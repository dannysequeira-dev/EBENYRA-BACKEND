package com.ebenyra.reconciliation.domain;

import java.util.UUID;

/**
 * The identity of a Ledger journal that moved a wallet's liability.
 *
 * @param intentHash absent for a journal older than the fingerprints
 * @param reservationId present on a settlement journal
 * @param reversalOf present on a reversal
 */
public record JournalFact(UUID journalId, UUID operationId, String intentHash, UUID reservationId, UUID reversalOf) {}

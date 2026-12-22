package com.ebenyra.ledger.domain.service.dto.response;

import java.util.UUID;

/**
 * What identifies a journal that moved a wallet's liability, for the recovery evidence of Reconciliation.
 *
 * @param intentHash the stored fingerprint of the original intent; absent for a journal older than the fingerprints
 * @param reservationId the reservation that a settlement journal settles; absent for any other
 * @param reversalOf the journal that a reversal reverses; absent for any other
 */
public record JournalFactView(
        UUID journalId, UUID operationId, String intentHash, UUID reservationId, UUID reversalOf) {}

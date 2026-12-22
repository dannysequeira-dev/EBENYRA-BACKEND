package com.ebenyra.ledger.domain.service.dto.response;

import java.util.UUID;

/** One player cash movement as the callers of the ledger see it. */
public record WalletJournal(UUID journalId, UUID operationId, String debit, String credit) {}

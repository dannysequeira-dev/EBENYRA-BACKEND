package com.ebenyra.ledger;

import java.util.UUID;

/** The effect of one journal on a wallet's player cash liability. */
public record WalletJournal(UUID journalId, UUID operationId, String debit, String credit) {}

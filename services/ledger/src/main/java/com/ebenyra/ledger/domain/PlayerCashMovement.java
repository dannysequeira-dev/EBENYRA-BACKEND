package com.ebenyra.ledger.domain;

import com.ebenyra.money.Money;
import java.util.UUID;

/** The effect of one journal on a wallet's player cash liability. */
public record PlayerCashMovement(UUID journalId, UUID operationId, Money debit, Money credit) {}

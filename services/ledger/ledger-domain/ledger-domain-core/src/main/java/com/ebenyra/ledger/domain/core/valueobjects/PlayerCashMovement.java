package com.ebenyra.ledger.domain.core.valueobjects;

import com.ebenyra.common.domain.money.Money;
import java.util.UUID;

/** The effect of one journal on a wallet's player cash liability. */
public record PlayerCashMovement(UUID journalId, UUID operationId, Money debit, Money credit) {}

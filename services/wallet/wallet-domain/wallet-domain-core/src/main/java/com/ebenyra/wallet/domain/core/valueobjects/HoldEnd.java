package com.ebenyra.wallet.domain.core.valueobjects;

import com.ebenyra.common.domain.money.Money;
import java.util.UUID;

/** The single terminal transition of a hold. */
public record HoldEnd(UUID holdId, HoldState state, Money captured, Money released, UUID operationId) {}

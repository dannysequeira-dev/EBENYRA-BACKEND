package com.ebenyra.transactions.domain.core.entities;

/**
 * An operation without a final outcome, as the recovery sees it at the start of a pass.
 *
 * @param legacy it has no derived identity (older than identity version 1), so its keys cannot be derived
 * @param quarantined only its original intent may complete it
 */
public record OperationUnderResolution(MoneyOperation operation, boolean legacy, boolean quarantined) {}

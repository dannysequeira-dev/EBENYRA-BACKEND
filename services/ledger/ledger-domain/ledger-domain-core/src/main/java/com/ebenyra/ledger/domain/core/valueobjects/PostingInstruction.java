package com.ebenyra.ledger.domain.core.valueobjects;

/**
 * One requested line, not yet validated. The amount stays text so that the journal parses it in the
 * order in which errors are reported.
 */
public record PostingInstruction(Account account, String accountRef, Side side, String amount) {}

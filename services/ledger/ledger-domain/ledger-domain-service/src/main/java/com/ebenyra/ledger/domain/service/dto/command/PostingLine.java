package com.ebenyra.ledger.domain.service.dto.command;

/**
 * One requested line of a posting, not yet validated. The amount stays text so that the journal parses it in the
 * order in which errors are reported.
 */
public record PostingLine(PostingAccount account, String accountRef, PostingSide side, String amount) {}

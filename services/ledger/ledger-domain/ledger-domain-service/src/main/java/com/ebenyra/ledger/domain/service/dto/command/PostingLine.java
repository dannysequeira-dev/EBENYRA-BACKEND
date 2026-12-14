package com.ebenyra.ledger.domain.service.dto.command;

import com.ebenyra.ledger.domain.core.valueobjects.Account;
import com.ebenyra.ledger.domain.core.valueobjects.Side;

/**
 * One requested line of a posting, not yet validated. The amount stays text so that the journal parses it in the
 * order in which errors are reported.
 */
public record PostingLine(Account account, String accountRef, Side side, String amount) {}

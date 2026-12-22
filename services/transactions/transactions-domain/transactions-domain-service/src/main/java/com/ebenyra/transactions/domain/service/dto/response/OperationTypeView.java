package com.ebenyra.transactions.domain.service.dto.response;

/** The type of an operation as the callers see it. The names are those of the operation types of the domain. */
public enum OperationTypeView {
    DEPOSIT,
    RESERVE,
    FINALIZE_WIN,
    FINALIZE_LOSS,
    FINALIZE_PAYOUT,
    CANCEL,
    REVERSE
}

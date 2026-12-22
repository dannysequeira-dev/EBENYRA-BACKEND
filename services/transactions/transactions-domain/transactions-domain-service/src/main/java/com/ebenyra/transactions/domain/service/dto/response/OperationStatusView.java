package com.ebenyra.transactions.domain.service.dto.response;

/**
 * The status of an operation as the callers see it. {@code PENDING} means the outcome is not yet known; it is never a
 * success.
 */
public enum OperationStatusView {
    PENDING,
    SUCCEEDED,
    REJECTED
}

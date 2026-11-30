package com.ebenyra.transactions.domain;

/** {@code PENDING} means the outcome is not yet known. It is never a success. */
public enum OperationStatus {
    PENDING,
    SUCCEEDED,
    REJECTED
}

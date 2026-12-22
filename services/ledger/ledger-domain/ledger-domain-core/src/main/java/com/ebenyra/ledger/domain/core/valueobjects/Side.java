package com.ebenyra.ledger.domain.core.valueobjects;

public enum Side {
    D,
    C;

    public Side opposite() {
        return this == D ? C : D;
    }
}

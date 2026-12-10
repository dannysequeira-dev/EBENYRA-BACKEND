package com.ebenyra.ledger.domain;

public enum Side {
    D,
    C;

    public Side opposite() {
        return this == D ? C : D;
    }
}

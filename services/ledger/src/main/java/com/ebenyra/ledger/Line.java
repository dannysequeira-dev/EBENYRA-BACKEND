package com.ebenyra.ledger;

/** One journal line as exchanged over the wire. The amount is a positive decimal string. */
public record Line(Account account, String accountRef, Side side, String amount) {

    public enum Side {
        D,
        C
    }
}

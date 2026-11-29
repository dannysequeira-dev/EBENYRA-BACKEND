package com.ebenyra.transactions;

/** What a reservation is for, and therefore which finalizations it accepts. */
public enum Product {
    CASINO,
    CASHIER_WITHDRAWAL;

    public boolean allows(OperationType finalization) {
        return switch (finalization) {
            case CANCEL -> true;
            case FINALIZE_WIN, FINALIZE_LOSS -> this == CASINO;
            case FINALIZE_PAYOUT -> this == CASHIER_WITHDRAWAL;
            case DEPOSIT, RESERVE, REVERSE -> false;
        };
    }

    public String reservePermission() {
        return "money:reserve:" + name();
    }
}

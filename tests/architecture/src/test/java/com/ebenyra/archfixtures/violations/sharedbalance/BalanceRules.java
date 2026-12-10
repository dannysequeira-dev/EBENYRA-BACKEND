package com.ebenyra.archfixtures.violations.sharedbalance;

public final class BalanceRules {

    public boolean allows(long amount) {
        return amount > 0;
    }
}

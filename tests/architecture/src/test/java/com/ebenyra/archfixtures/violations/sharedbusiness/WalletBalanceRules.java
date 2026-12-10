package com.ebenyra.archfixtures.violations.sharedbusiness;

public final class WalletBalanceRules {

    public boolean allows(long amount) {
        return amount > 0;
    }
}

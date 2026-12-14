package com.ebenyra.wallet.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.domain.Wallet;
import com.ebenyra.wallet.domain.WalletEvent;

/** Publishes what a decision did, in the transaction of the decision. */
public interface WalletEventPublisher {

    void publish(Scope scope, Wallet after, WalletEvent event);
}

package com.ebenyra.wallet.domain.service.ports.output;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.domain.core.entities.Wallet;
import com.ebenyra.wallet.domain.core.events.WalletEvent;

/** Publishes what a decision did, in the transaction of the decision. */
public interface WalletEventPublisher {

    void publish(Scope scope, Wallet after, WalletEvent event);
}

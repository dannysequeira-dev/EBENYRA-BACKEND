package com.ebenyra.wallet.domain.service.ports.output;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.domain.service.dto.message.WalletMessage;

/** Publishes what a decision did, in the transaction of the decision. */
public interface WalletEventPublisher {

    void publish(Scope scope, WalletMessage message);
}

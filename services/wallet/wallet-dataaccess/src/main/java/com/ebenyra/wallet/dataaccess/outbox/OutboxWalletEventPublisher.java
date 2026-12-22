package com.ebenyra.wallet.dataaccess.outbox;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.domain.service.dto.message.WalletMessage;
import com.ebenyra.wallet.domain.service.ports.output.WalletEventPublisher;

/** Writes wallet facts to the versioned outbox envelope of this producer. */
public class OutboxWalletEventPublisher implements WalletEventPublisher {

    private static final String AGGREGATE = "Wallet";

    private final OutboxWriter outbox;

    public OutboxWalletEventPublisher(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    @Override
    public void publish(Scope scope, WalletMessage message) {
        outbox.append(
                scope, message.type(), AGGREGATE, message.aggregateId(), message.aggregateVersion(), message.payload());
    }
}

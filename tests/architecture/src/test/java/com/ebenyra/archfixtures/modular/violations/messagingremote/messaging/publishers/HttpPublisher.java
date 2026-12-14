package com.ebenyra.archfixtures.modular.violations.messagingremote.messaging.publishers;

import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

/** Guards its transaction, and still may not call another system from messaging. */
public final class HttpPublisher {

    public void send(RestClient client) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote call inside a transaction");
        }
        client.post().uri("/changes").retrieve().toBodilessEntity();
    }
}

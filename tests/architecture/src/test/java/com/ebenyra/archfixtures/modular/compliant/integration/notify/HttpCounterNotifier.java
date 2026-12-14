package com.ebenyra.archfixtures.modular.compliant.integration.notify;

import com.ebenyra.archfixtures.modular.compliant.domain.service.dto.response.CounterDto;
import com.ebenyra.archfixtures.modular.compliant.domain.service.ports.output.CounterNotifier;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

public final class HttpCounterNotifier implements CounterNotifier {

    private final RestClient client;

    public HttpCounterNotifier(RestClient client) {
        this.client = client;
    }

    @Override
    public void changed(CounterDto counter) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote call inside a transaction");
        }
        client.post().uri("/changes").body(counter).retrieve().toBodilessEntity();
    }
}

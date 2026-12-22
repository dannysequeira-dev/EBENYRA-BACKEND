package com.ebenyra.archfixtures.modular.violations.unguarded.messaging.publishers;

import org.springframework.web.client.RestClient;

public final class UnguardedPublisher {

    public void send(RestClient client) {
        client.post().uri("/changes").retrieve().toBodilessEntity();
    }
}

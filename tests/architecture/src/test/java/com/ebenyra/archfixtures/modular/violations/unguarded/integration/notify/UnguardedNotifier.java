package com.ebenyra.archfixtures.modular.violations.unguarded.integration.notify;

import org.springframework.web.client.RestClient;

public final class UnguardedNotifier {

    public void send(RestClient client) {
        client.post().uri("/changes").retrieve().toBodilessEntity();
    }
}

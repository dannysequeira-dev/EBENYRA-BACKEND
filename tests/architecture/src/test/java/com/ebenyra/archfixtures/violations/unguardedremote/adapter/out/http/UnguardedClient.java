package com.ebenyra.archfixtures.violations.unguardedremote.adapter.out.http;

import org.springframework.web.client.RestClient;

public final class UnguardedClient {

    public String read(RestClient client) {
        return client.get().uri("/value").retrieve().body(String.class);
    }
}

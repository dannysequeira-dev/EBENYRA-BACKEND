package com.ebenyra.archfixtures.modular.violations.dataaccessweb.dataaccess.tally.adapters;

import org.springframework.web.client.RestClient;

public final class CallingStore {

    public String read(RestClient client) {
        return client.get().uri("/tally").retrieve().body(String.class);
    }
}

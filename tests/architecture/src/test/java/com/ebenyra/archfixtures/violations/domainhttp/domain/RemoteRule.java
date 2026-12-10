package com.ebenyra.archfixtures.violations.domainhttp.domain;

import java.net.http.HttpClient;

public final class RemoteRule {

    public boolean allows(HttpClient client) {
        return client != null;
    }
}

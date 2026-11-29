package com.ebenyra.archfixtures.violations.domainspringjdbc.domain;

import org.springframework.jdbc.core.simple.JdbcClient;

public final class ClientRule {

    public boolean allows(JdbcClient client) {
        return client != null;
    }
}

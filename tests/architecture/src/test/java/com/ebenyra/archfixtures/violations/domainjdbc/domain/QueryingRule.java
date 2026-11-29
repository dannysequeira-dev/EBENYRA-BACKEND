package com.ebenyra.archfixtures.violations.domainjdbc.domain;

import java.sql.Connection;

public final class QueryingRule {

    public boolean allows(Connection connection) {
        return connection != null;
    }
}

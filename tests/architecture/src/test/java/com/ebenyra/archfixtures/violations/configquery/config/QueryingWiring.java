package com.ebenyra.archfixtures.violations.configquery.config;

import org.springframework.jdbc.core.simple.JdbcClient;

public final class QueryingWiring {

    public long limit(JdbcClient jdbc) {
        return jdbc.sql("SELECT 1").query(Long.class).single();
    }
}

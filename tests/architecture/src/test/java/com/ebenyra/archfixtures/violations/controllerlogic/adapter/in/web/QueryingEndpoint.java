package com.ebenyra.archfixtures.violations.controllerlogic.adapter.in.web;

import org.springframework.jdbc.core.simple.JdbcClient;

public final class QueryingEndpoint {

    private final JdbcClient jdbc;

    public QueryingEndpoint(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long balance() {
        return jdbc.sql("SELECT 1").query(Long.class).single();
    }
}

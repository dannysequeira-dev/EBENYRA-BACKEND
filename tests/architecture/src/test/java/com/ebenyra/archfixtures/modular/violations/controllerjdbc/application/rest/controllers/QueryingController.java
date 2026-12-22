package com.ebenyra.archfixtures.modular.violations.controllerjdbc.application.rest.controllers;

import org.springframework.jdbc.core.simple.JdbcClient;

public final class QueryingController {

    public long count(JdbcClient jdbc) {
        return jdbc.sql("SELECT 1").query(Long.class).single();
    }
}

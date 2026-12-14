package com.ebenyra.archfixtures.modular.violations.servicedriver.domain.service.services;

import org.springframework.jdbc.core.simple.JdbcClient;

public final class QueryingServiceImpl {

    public long count(JdbcClient jdbc) {
        return jdbc.sql("SELECT 1").query(Long.class).single();
    }
}

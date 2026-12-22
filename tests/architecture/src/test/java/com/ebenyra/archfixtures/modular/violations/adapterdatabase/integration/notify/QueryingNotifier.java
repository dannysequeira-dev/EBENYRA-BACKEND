package com.ebenyra.archfixtures.modular.violations.adapterdatabase.integration.notify;

import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class QueryingNotifier {

    public JdbcClient client(DataSource source) {
        return JdbcClient.create(source);
    }
}

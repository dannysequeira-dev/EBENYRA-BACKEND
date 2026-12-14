package com.ebenyra.infrastructure.recoveryadmission;

import com.ebenyra.common.recoverytrust.FenceTimeouts;
import com.zaxxer.hikari.HikariDataSource;
import java.util.Properties;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/**
 * The pool of the gate role: the one place from which the recovery gate row is updated and its events are inserted.
 * It is deliberately not a {@link DataSource} bean, which would replace the runtime data source of the service.
 * The role has rights on the two gate tables and on nothing else, so a statement run through any other pool of the
 * service, or through the runtime role in any way, cannot move the gate.
 */
public final class GateDatabase implements AutoCloseable {

    private final HikariDataSource dataSource;
    private final JdbcClient jdbc;
    private final DataSourceTransactionManager manager;

    private GateDatabase(HikariDataSource dataSource) {
        this.dataSource = dataSource;
        this.jdbc = JdbcClient.create(dataSource);
        this.manager = new DataSourceTransactionManager(dataSource);
    }

    /**
     * Opens the pool. It does not connect yet, so a database that is not reachable at start-up leaves the service
     * fenced and does not stop it. A missing setting stops it.
     */
    public static GateDatabase open(GateDatabaseProperties properties) {
        if (blank(properties.url()) || blank(properties.username()) || blank(properties.password())) {
            throw new IllegalStateException("The gate role is not configured: set ebenyra.gate-db.url, .username and"
                    + " .password. The service never moves its recovery gate with its runtime role.");
        }
        HikariDataSource source = new HikariDataSource();
        source.setPoolName("recovery-gate");
        source.setJdbcUrl(properties.url());
        source.setUsername(properties.username());
        source.setPassword(properties.password());
        source.setMaximumPoolSize(properties.maxPoolSize());
        source.setMinimumIdle(0);
        source.setConnectionTimeout(3000);
        source.setInitializationFailTimeout(-1);
        Properties options = new Properties();
        // The bounds of the runtime pool: the change of the gate waits for the transactions that were admitted
        // before it, which the transaction timeout limits.
        options.setProperty(
                "options",
                "-c lock_timeout=3000 -c statement_timeout=5000 -c transaction_timeout="
                        + FenceTimeouts.SERVICE_TRANSACTION_TIMEOUT.toMillis());
        source.setDataSourceProperties(options);
        return new GateDatabase(source);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    public JdbcClient jdbc() {
        return jdbc;
    }

    /**
     * The coordinator of the gate of a service. It is built here, so that the transaction manager of this pool never
     * leaves the class: the runtime code of a service has no way to run a statement through the gate role.
     *
     * @param runtime the runtime pool of the service, whose role the gate role must differ from
     */
    public FenceCoordinator coordinator(FenceMonitor monitor, FenceProperties properties, JdbcClient runtime) {
        return new FenceCoordinator(monitor, jdbc, manager, properties, () -> separateFrom(runtime));
    }

    /**
     * Refuses a gate role that is the runtime role: that would silently remove the separation. A database that
     * cannot be reached answers {@code false}, and the gate is not moved until it has been checked.
     */
    public boolean separateFrom(JdbcClient runtime) {
        String gate = jdbc.sql("SELECT current_user").query(String.class).single();
        String app = runtime.sql("SELECT current_user").query(String.class).single();
        if (gate.equals(app)) {
            throw new IllegalStateException(
                    "The gate role and the runtime role are both " + gate + "; the gate role must be another role");
        }
        return true;
    }

    @Override
    public void close() {
        dataSource.close();
    }
}

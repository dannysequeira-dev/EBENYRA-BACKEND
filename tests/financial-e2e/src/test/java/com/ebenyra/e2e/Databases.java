package com.ebenyra.e2e;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** What a test reads from, and holds locked in, the private databases of the services. */
final class Databases {

    private Databases() {}

    /** Every row of a query as the owner, with the columns joined by {@code |}. */
    static List<String> rows(String service, String sql, Object... parameters) {
        try (Connection connection = Kernel.connect(service, service + "_owner");
                PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            try (ResultSet result = statement.executeQuery()) {
                List<String> rows = new ArrayList<>();
                while (result.next()) {
                    List<String> columns = new ArrayList<>();
                    for (int i = 1; i <= result.getMetaData().getColumnCount(); i++) {
                        columns.add(result.getString(i));
                    }
                    rows.add(String.join("|", columns));
                }
                return rows;
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    static String value(String service, String sql, Object... parameters) {
        List<String> rows = rows(service, sql, parameters);
        if (rows.size() != 1) {
            throw new IllegalStateException("Expected one row, found " + rows + " for " + sql);
        }
        return rows.getFirst();
    }

    static void execute(String service, String sql) {
        try (Connection connection = Kernel.connect(service, service + "_owner");
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Takes a lock in an open transaction and keeps it until closed, which rolls it back. */
    static Lock lock(String service, String sql) {
        try {
            Connection connection = Kernel.connect(service, service + "_owner");
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute(sql);
            }
            return () -> {
                try (connection) {
                    connection.rollback();
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            };
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    interface Lock extends AutoCloseable {

        @Override
        void close();
    }

    /**
     * The sessions of a service role that match a condition. Only the administrator can see what the
     * sessions of another role wait for; any other role sees nothing and would wait for nothing.
     */
    private static int sessions(String service, String condition) {
        String sql = "SELECT count(*) FROM pg_stat_activity WHERE datname = ? AND usename = ? AND " + condition;
        try (Connection connection = Kernel.administrator();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, "db_" + service);
            statement.setString(2, service + "_app");
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Waits until that many sessions of the service role are stopped by a lock. */
    static void awaitBlockedSessions(String service, int count) {
        Kernel.await(() -> sessions(service, "wait_event_type = 'Lock'"), blocked -> blocked >= count);
    }

    /** Waits until no session of the service role still has work or an open transaction. */
    static void awaitNoBusySession(String service) {
        Kernel.await(() -> sessions(service, "state <> 'idle'"), busy -> busy == 0);
    }
}

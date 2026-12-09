package com.ebenyra.e2e;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** What a test reads from, and holds locked in, the private databases of the services. */
final class Databases {

    private Databases() {}

    /** Every role other than the owner that connects to the database of a service, as the cluster provisions them. */
    static String runtimeRoles(String service) {
        return service + "_app, " + service + "_gate, " + service + "_backup, " + service + "_ro";
    }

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
        try (Connection connection = Kernel.connect(service, service + "_owner")) {
            connection.setAutoCommit(false);
            // An operator's repair is a change like any other: it needs an admitted transaction.
            Kernel.admit(connection, "REGULAR");
            try (Statement statement = connection.createStatement()) {
                statement.execute(sql);
            }
            connection.commit();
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

    /** Runs a command on the database server, as an operator would. A non-zero exit fails it. */
    private static void onServer(String command) {
        administer("COPY (SELECT 1) TO PROGRAM '" + command + "'");
    }

    private static void administer(String statement) {
        try (Connection connection = Kernel.administrator();
                Statement query = connection.createStatement()) {
            query.execute(statement);
        } catch (SQLException e) {
            throw new IllegalStateException(statement, e);
        }
    }

    private static String dumpFile(String service) {
        return "/tmp/db_" + service + ".dump";
    }

    static void dump(String service) {
        onServer("pg_dump -U sandbox_admin --format=custom --file=" + dumpFile(service) + " db_" + service);
    }

    /** A new, empty database of a service, provisioned as the cluster provisions one. */
    static void fresh(String service) {
        String database = "db_" + service;
        administer("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        administer("CREATE DATABASE " + database + " OWNER " + service + "_owner");
        administer("REVOKE CONNECT, TEMPORARY ON DATABASE " + database + " FROM PUBLIC");
        administer("GRANT CONNECT ON DATABASE " + database + " TO " + runtimeRoles(service));
        try (Connection connection = DriverManager.getConnection(
                        Kernel.jdbcUrl(service), "sandbox_admin", "sandbox-admin-synthetic");
                Statement statement = connection.createStatement()) {
            statement.execute("REVOKE ALL ON SCHEMA public FROM PUBLIC");
            statement.execute("GRANT USAGE, CREATE ON SCHEMA public TO " + service + "_owner");
            statement.execute("GRANT USAGE ON SCHEMA public TO " + runtimeRoles(service));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Replaces the database of a service with its last dump. */
    static void dropAndRestore(String service) {
        restore(service);
        onServer("rm -f " + dumpFile(service));
    }

    /** Like {@link #dropAndRestore}, but keeps the dump, so that a database can be restored to it twice. */
    static void restoreKeepingTheDump(String service) {
        restore(service);
    }

    private static void restore(String service) {
        restore(service, dumpFile(service));
    }

    private static void restore(String service, String file) {
        String database = "db_" + service;
        administer("DROP DATABASE " + database + " WITH (FORCE)");
        administer("CREATE DATABASE " + database + " OWNER " + service + "_owner");
        // Database privileges live outside a single-database dump and must be applied again.
        administer("REVOKE CONNECT, TEMPORARY ON DATABASE " + database + " FROM PUBLIC");
        administer("GRANT CONNECT ON DATABASE " + database + " TO " + runtimeRoles(service));
        onServer("pg_restore -U sandbox_admin --exit-on-error --dbname=" + database + " " + file);
    }

    /** The bytes of the last dump of a service, read from the database server by the administrator. */
    static byte[] dumpBytes(String service) {
        try (Connection connection = Kernel.administrator();
                PreparedStatement statement =
                        connection.prepareStatement("SELECT pg_read_binary_file('" + dumpFile(service) + "')");
                ResultSet result = statement.executeQuery()) {
            result.next();
            return result.getBytes(1);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Keeps the last dump of a service under a name, so that a later dump does not replace it. */
    static void keepDump(String service, String name) {
        onServer("cp " + dumpFile(service) + " " + keptFile(service, name));
    }

    /** Replaces the database of a service with a dump that was kept under a name. */
    static void restoreKept(String service, String name) {
        restore(service, keptFile(service, name));
    }

    static void discardKept(String service, String name) {
        onServer("rm -f " + keptFile(service, name));
    }

    private static String keptFile(String service, String name) {
        return "/tmp/db_" + service + "." + name + ".dump";
    }

    /** Removes the dump of a service from the database server. */
    static void discardDump(String service) {
        onServer("rm -f " + dumpFile(service));
    }

    static String walPosition() {
        try (Connection connection = Kernel.administrator();
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("SELECT pg_current_wal_lsn()")) {
            result.next();
            return result.getString(1);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Restores the last dump of a service into a scratch database named {@code db_<scratch>}, as a backup job and a
     * verifier do, so that facts are read from a copy and never from the running database.
     */
    static void restoreScratch(String service, String scratch) {
        String database = "db_" + scratch;
        administer("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        administer("CREATE DATABASE " + database + " OWNER " + service + "_owner");
        onServer("pg_restore -U sandbox_admin --exit-on-error --dbname=" + database + " " + dumpFile(service));
    }

    /**
     * A dump of a service by its backup role, which can read the database and write nothing, to a file on the
     * database server. The sandbox trusts local connections, so this exercises the privileges of the role, not its
     * password.
     */
    static void dumpAsBackupRole(String service, String file) {
        onServer("pg_dump -U " + service + "_backup --format=custom --file=" + file + " db_" + service);
    }

    /** A restore into an existing database by the restore role, which is no superuser, as the owner of the service. */
    static void restoreAsRestoreRole(String service, String database, String file) {
        onServer("pg_restore -U dr_restore --role=" + service + "_owner --exit-on-error --dbname=" + database + " "
                + file);
    }

    static void removeServerFile(String file) {
        onServer("rm -f " + file);
    }

    static void dropScratch(String scratch) {
        administer("DROP DATABASE IF EXISTS db_" + scratch + " WITH (FORCE)");
    }

    /** Rows of a query in a scratch database, as the administrator, with the columns joined by {@code |}. */
    static List<String> scratchRows(String scratch, String sql) {
        try (Connection connection = DriverManager.getConnection(
                        Kernel.jdbcUrl(scratch), "sandbox_admin", "sandbox-admin-synthetic");
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            List<String> rows = new ArrayList<>();
            while (result.next()) {
                List<String> columns = new ArrayList<>();
                for (int i = 1; i <= result.getMetaData().getColumnCount(); i++) {
                    columns.add(result.getString(i));
                }
                rows.add(String.join("|", columns));
            }
            return rows;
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

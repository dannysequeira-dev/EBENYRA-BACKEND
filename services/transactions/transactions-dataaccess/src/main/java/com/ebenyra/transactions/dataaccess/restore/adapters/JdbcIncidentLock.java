package com.ebenyra.transactions.dataaccess.restore.adapters;

import com.ebenyra.transactions.domain.service.ports.dataaccess.IncidentLock;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Repository;

/**
 * A session advisory lock of PostgreSQL on a connection that this call holds for as long as the work runs. A
 * second call for the same incident waits for it and then reads the pass numbers that the first one left. If the
 * connection is lost, the lock is released by the server.
 */
@Repository
public class JdbcIncidentLock implements IncidentLock {

    private final ObjectProvider<DataSource> dataSources;

    public JdbcIncidentLock(ObjectProvider<DataSource> dataSources) {
        this.dataSources = dataSources;
    }

    @Override
    public <T> T exclusively(UUID incidentId, Supplier<T> work) {
        long key = incidentId.getMostSignificantBits() ^ Long.rotateLeft(incidentId.getLeastSignificantBits(), 1);
        try (Connection connection = dataSources.getObject().getConnection()) {
            connection.setAutoCommit(true);
            run(connection, "SELECT pg_advisory_lock(?)", key);
            try {
                return work.get();
            } finally {
                run(connection, "SELECT pg_advisory_unlock(?)", key);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The lock of the incident could not be taken", e);
        }
    }

    private static void run(Connection connection, String sql, long key) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, key);
            statement.execute();
        }
    }
}

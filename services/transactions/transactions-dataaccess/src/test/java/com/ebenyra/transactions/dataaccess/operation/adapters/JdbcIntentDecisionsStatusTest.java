package com.ebenyra.transactions.dataaccess.operation.adapters;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.valueobjects.IntentDenial;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Characterization of how the stored HTTP status of a verdict and the error kind of the domain stand for each other.
 * Rows that are already stored hold these numbers, so the pairs are a compatibility surface.
 */
class JdbcIntentDecisionsStatusTest {

    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());

    /** The position of the status among the parameters of the insert. */
    private static final int STATUS_PARAMETER = 8;

    private static Optional<IntentDenial> stored(int status) throws SQLException {
        ResultSet rows = mock(ResultSet.class);
        when(rows.next()).thenReturn(true, false);
        when(rows.getString("payload_hash")).thenReturn("a".repeat(64));
        when(rows.getInt("http_status")).thenReturn(status);
        when(rows.getString("code")).thenReturn("SYNTHETIC_CODE");
        when(rows.getString("message")).thenReturn("Synthetic message");
        PreparedStatement statement = mock(PreparedStatement.class);
        when(statement.executeQuery()).thenReturn(rows);
        return decisions(statement).findDenial(SCOPE, "caller", OperationType.DEPOSIT, "synthetic-key");
    }

    private static JdbcIntentDecisions decisions(PreparedStatement statement) throws SQLException {
        Connection connection = mock(Connection.class);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        DataSource database = mock(DataSource.class);
        when(database.getConnection()).thenReturn(connection);
        return new JdbcIntentDecisions(JdbcClient.create(database));
    }

    @ParameterizedTest
    @CsvSource({"400, INVALID", "403, FORBIDDEN", "404, NOT_FOUND", "409, CONFLICT", "503, UNAVAILABLE"})
    void aStoredStatusIsReadAsItsKind(int status, ErrorKind kind) throws SQLException {
        IntentDenial denial = stored(status).orElseThrow();

        assertThat(denial).isEqualTo(new IntentDenial("a".repeat(64), kind, "SYNTHETIC_CODE", "Synthetic message"));
        // A stored verdict is final.
        assertThat(denial.toProblem().retryable()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 200, 202, 401, 422, 429, 500, 502, 999})
    void aStoredStatusWithoutAKindFailsClosed(int status) {
        assertThatThrownBy(() -> stored(status)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @CsvSource({"INVALID, 400", "FORBIDDEN, 403", "NOT_FOUND, 404", "CONFLICT, 409", "UNAVAILABLE, 503"})
    void aDenialIsStoredWithTheStatusOfItsKind(ErrorKind kind, int status) throws SQLException {
        PreparedStatement statement = mock(PreparedStatement.class);
        when(statement.executeUpdate()).thenReturn(1);

        boolean recorded = decisions(statement)
                .deny(
                        SCOPE,
                        "caller",
                        OperationType.DEPOSIT,
                        "synthetic-key",
                        "a".repeat(64),
                        new Problem(kind, "SYNTHETIC_CODE", "Synthetic message", false));

        assertThat(recorded).isTrue();
        verify(statement).setObject(STATUS_PARAMETER, status);
    }
}

package com.ebenyra.infrastructure.dataaccess;

import com.ebenyra.common.application.ports.IdempotentCommands;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Idempotent command execution backed by the owning service {@code command_receipt} table.
 *
 * <p>The key row is inserted before the effect, in the same transaction. A concurrent duplicate
 * blocks on the unique key until the first attempt commits (and then replays it) or rolls back (and
 * then executes). A rejected business outcome returned as a value is recorded and replayed; a thrown
 * exception rolls back and records nothing.
 */
public class CommandReceipts implements IdempotentCommands {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public CommandReceipts(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public <T> T execute(Scope scope, String commandKey, String hash, Class<T> type, Supplier<T> effect) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Commands require a transaction");
        }
        if (commandKey == null || !commandKey.matches("[A-Za-z0-9._:-]{1,160}")) {
            throw Problem.invalid("INVALID_COMMAND_KEY", "A well-formed command key is required");
        }
        int inserted = jdbc.sql("""
                        INSERT INTO command_receipt (tenant_id, book_id, command_key, payload_hash)
                        VALUES (:tenant, :book, :key, :hash)
                        ON CONFLICT DO NOTHING""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("key", commandKey)
                .param("hash", hash)
                .update();
        if (inserted == 0) {
            return replay(scope, commandKey, hash, type);
        }
        T result = effect.get();
        jdbc.sql("""
                        UPDATE command_receipt SET response = :response
                        WHERE tenant_id = :tenant AND book_id = :book AND command_key = :key""")
                .param("response", json.writeValueAsString(result))
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("key", commandKey)
                .update();
        return result;
    }

    private <T> T replay(Scope scope, String commandKey, String hash, Class<T> type) {
        return jdbc.sql("""
                        SELECT payload_hash, response FROM command_receipt
                        WHERE tenant_id = :tenant AND book_id = :book AND command_key = :key""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("key", commandKey)
                .query((row, n) -> {
                    if (!row.getString("payload_hash").equals(hash)) {
                        throw Problem.conflict("IDEMPOTENCY_CONFLICT", "The command key was used with another payload");
                    }
                    return json.readValue(row.getString("response"), type);
                })
                .single();
    }
}

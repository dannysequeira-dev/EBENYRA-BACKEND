package com.ebenyra.wallet.dataaccess.wallet.adapters;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.domain.service.dto.receipt.ReceiptDocument;
import com.ebenyra.wallet.domain.service.ports.dataaccess.StoredReceipts;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** Plain SQL over {@code command_receipt}. {@link #find} only reads. */
@Repository
public class JdbcStoredReceipts implements StoredReceipts {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcStoredReceipts(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<Stored> find(Scope scope, String commandKey) {
        return jdbc.sql("""
                        SELECT response, operation_id, intent_hash FROM command_receipt
                        WHERE tenant_id = :tenant AND book_id = :book AND command_key = :key
                            AND response IS NOT NULL""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("key", commandKey)
                .query((row, n) -> {
                    ReceiptDocument stored = json.readValue(row.getString("response"), ReceiptDocument.class);
                    return new Stored(
                            stored.status().name(),
                            stored.reason(),
                            stored.walletId(),
                            stored.movementId(),
                            stored.available(),
                            stored.held(),
                            stored.currency(),
                            stored.walletVersion(),
                            row.getObject("operation_id", UUID.class),
                            row.getString("intent_hash"));
                })
                .optional();
    }

    @Override
    public void identify(Scope scope, String commandKey, UUID operationId, String intentHash) {
        int updated = jdbc.sql("""
                        UPDATE command_receipt SET operation_id = :operation, intent_hash = :intent
                        WHERE tenant_id = :tenant AND book_id = :book AND command_key = :key
                            AND response IS NULL AND operation_id IS NULL""")
                .param("operation", operationId)
                .param("intent", intentHash)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("key", commandKey)
                .update();
        if (updated != 1) {
            throw Problem.conflict("RECEIPT_IDENTITY", "The receipt of this command cannot be identified");
        }
    }
}

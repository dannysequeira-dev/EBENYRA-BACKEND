package com.ebenyra.wallet.dataaccess.wallet.adapters;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.domain.service.ports.dataaccess.OperationClaims;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Plain SQL, so that the arbitration between two first claims stays explicit (ADR-013). */
@Repository
public class JdbcOperationClaims implements OperationClaims {

    private final JdbcClient jdbc;

    public JdbcOperationClaims(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String claim(Scope scope, UUID operationId, String intentHash) {
        jdbc.sql("""
                        INSERT INTO operation_claim (tenant_id, book_id, operation_id, intent_hash)
                        VALUES (:tenant, :book, :operation, :intent)
                        ON CONFLICT (tenant_id, book_id, operation_id) DO NOTHING""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("operation", operationId)
                .param("intent", intentHash)
                .update();
        return jdbc.sql("""
                        SELECT intent_hash FROM operation_claim
                        WHERE tenant_id = :tenant AND book_id = :book AND operation_id = :operation""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("operation", operationId)
                .query(String.class)
                .single();
    }
}

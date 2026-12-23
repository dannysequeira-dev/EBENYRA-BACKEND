package com.ebenyra.sportscatalog.adapter.out.persistence;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.sportscatalog.application.port.CatalogReceipts;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Plain SQL on the connection of the ORM transaction: a concurrent duplicate waits on the key. */
@Repository
public class JdbcCatalogReceipts implements CatalogReceipts {

    private record Stored(String hash, Result result) {}

    private final JdbcClient jdbc;

    public JdbcCatalogReceipts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Result> claim(UUID tenantId, String key, String requestHash) {
        int claimed = jdbc.sql("""
                        INSERT INTO command_receipt (tenant_id, command_key, request_hash)
                        VALUES (:tenant, :key, :hash)
                        ON CONFLICT DO NOTHING""")
                .param("tenant", tenantId)
                .param("key", key)
                .param("hash", requestHash)
                .update();
        if (claimed == 1) {
            return Optional.empty();
        }
        Stored stored = jdbc.sql("""
                        SELECT request_hash, entry_id, revision FROM command_receipt
                        WHERE tenant_id = :tenant AND command_key = :key""")
                .param("tenant", tenantId)
                .param("key", key)
                .query((row, n) -> new Stored(
                        row.getString("request_hash"),
                        new Result(row.getObject("entry_id", UUID.class), row.getInt("revision"))))
                .single();
        if (!stored.hash().equals(requestHash)) {
            throw Problem.conflict("IDEMPOTENCY_CONFLICT", "The command key was used with another payload");
        }
        return Optional.of(stored.result());
    }

    @Override
    public void complete(UUID tenantId, String key, Result result) {
        jdbc.sql("""
                        UPDATE command_receipt SET entry_id = :entry, revision = :revision
                        WHERE tenant_id = :tenant AND command_key = :key""")
                .param("entry", result.entryId())
                .param("revision", result.revision())
                .param("tenant", tenantId)
                .param("key", key)
                .update();
    }
}

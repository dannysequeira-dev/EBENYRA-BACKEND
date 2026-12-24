package com.ebenyra.eventlifecycle.dataaccess.event.adapters;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.eventlifecycle.dataaccess.event.entities.ReceiptDocument;
import com.ebenyra.eventlifecycle.dataaccess.event.mappers.FixtureDocumentMapper;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.RelationType;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.Relationship;
import com.ebenyra.eventlifecycle.domain.service.ports.dataaccess.EventReceipts;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/** Tenant-keyed receipts. A concurrent duplicate waits on the key until the first commits or rolls back. */
public final class JdbcEventReceipts implements EventReceipts {

    private record Stored(String hash, String response) {}

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcEventReceipts(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<Outcome> find(UUID tenantId, String key, String requestHash) {
        Optional<Stored> stored = jdbc.sql("""
                        SELECT request_hash, response FROM command_receipt
                        WHERE tenant_id = :tenant AND command_key = :key""")
                .param("tenant", tenantId)
                .param("key", key)
                .query((row, n) -> new Stored(row.getString("request_hash"), row.getString("response")))
                .optional();
        return stored.map(receipt -> {
            if (!receipt.hash().equals(requestHash)) {
                throw Problem.conflict("IDEMPOTENCY_CONFLICT", "The command key was used with another payload");
            }
            return outcome(receipt.response());
        });
    }

    @Override
    public Optional<Outcome> claim(UUID tenantId, String key, String requestHash) {
        int claimed = jdbc.sql("""
                        INSERT INTO command_receipt (tenant_id, command_key, request_hash)
                        VALUES (:tenant, :key, :hash)
                        ON CONFLICT DO NOTHING""")
                .param("tenant", tenantId)
                .param("key", key)
                .param("hash", requestHash)
                .update();
        return claimed == 1 ? Optional.empty() : find(tenantId, key, requestHash);
    }

    @Override
    public void complete(UUID tenantId, String key, Outcome outcome) {
        Relationship link = outcome.relationship();
        ReceiptDocument document = new ReceiptDocument(
                outcome.fixtures().stream().map(FixtureDocumentMapper::document).toList(),
                link == null
                        ? null
                        : new ReceiptDocument.Link(link.id(), link.type().name(), link.sourceId(), link.targetId()));
        jdbc.sql("""
                        UPDATE command_receipt SET response = CAST(:response AS jsonb)
                        WHERE tenant_id = :tenant AND command_key = :key""")
                .param("response", json.writeValueAsString(document))
                .param("tenant", tenantId)
                .param("key", key)
                .update();
    }

    private Outcome outcome(String response) {
        ReceiptDocument document = json.readValue(response, ReceiptDocument.class);
        ReceiptDocument.Link link = document.relationship();
        return new Outcome(
                document.fixtures().stream().map(FixtureDocumentMapper::fixture).toList(),
                link == null
                        ? null
                        : new Relationship(
                                link.id(), RelationType.valueOf(link.type()), link.sourceId(), link.targetId()));
    }
}

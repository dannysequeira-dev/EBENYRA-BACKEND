package com.ebenyra.marketcatalog.dataaccess.market.adapters;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.marketcatalog.dataaccess.market.entities.StoredDocuments;
import com.ebenyra.marketcatalog.dataaccess.market.mappers.StoredMapper;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SelectionOption;
import com.ebenyra.marketcatalog.domain.service.ports.dataaccess.MarketReceipts;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Plain SQL on the connection of the ORM transaction: a concurrent duplicate waits on the key. */
public final class JdbcMarketReceipts implements MarketReceipts {

    private record Stored(String hash, String response) {}

    private final JdbcClient jdbc;
    private final StoredMapper mapper;

    public JdbcMarketReceipts(JdbcClient jdbc, StoredMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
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
        StoredDocuments answer = new StoredDocuments(
                outcome.definition() == null
                        ? null
                        : new StoredDocuments.Definition(
                                StoredMapper.values(outcome.definition()),
                                outcome.revision().revision(),
                                outcome.revision().active(),
                                outcome.revision().name(),
                                StoredMapper.content(outcome.revision())),
                outcome.market() == null
                        ? null
                        : new StoredDocuments.Market(
                                mapper.values(outcome.market()),
                                outcome.market().selections().stream()
                                        .map(option ->
                                                new StoredDocuments.Selection(option.outcome(), option.participantId()))
                                        .toList()));
        jdbc.sql("""
                        UPDATE command_receipt SET response = CAST(:response AS jsonb)
                        WHERE tenant_id = :tenant AND command_key = :key""")
                .param("response", mapper.encode(answer))
                .param("tenant", tenantId)
                .param("key", key)
                .update();
    }

    private Outcome outcome(String response) {
        StoredDocuments answer = mapper.decode(response, StoredDocuments.class);
        StoredDocuments.Definition definition = answer.definition();
        if (definition != null) {
            return new Outcome(
                    StoredMapper.definition(definition.values()),
                    StoredMapper.revision(
                            definition.revision(), definition.active(), definition.name(), definition.content()),
                    null);
        }
        StoredDocuments.Market market = answer.market();
        return new Outcome(
                null,
                null,
                mapper.market(
                        market.values(),
                        market.selections().stream()
                                .map(option -> new SelectionOption(option.outcome(), option.participantId()))
                                .toList()));
    }
}

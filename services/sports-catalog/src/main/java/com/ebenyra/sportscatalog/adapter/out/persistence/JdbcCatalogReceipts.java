package com.ebenyra.sportscatalog.adapter.out.persistence;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.sportscatalog.application.port.CatalogReceipts;
import com.ebenyra.sportscatalog.domain.CatalogEntry;
import com.ebenyra.sportscatalog.domain.CatalogRevision;
import com.ebenyra.sportscatalog.domain.CatalogSnapshot;
import com.ebenyra.sportscatalog.domain.CatalogState;
import com.ebenyra.sportscatalog.domain.Definition;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Plain SQL on the connection of the ORM transaction: a concurrent duplicate waits on the key. */
@Repository
public class JdbcCatalogReceipts implements CatalogReceipts {

    private record Stored(String hash, String response) {}

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcCatalogReceipts(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<CatalogSnapshot> claim(UUID tenantId, String key, String requestHash) {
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
                        SELECT request_hash, response FROM command_receipt
                        WHERE tenant_id = :tenant AND command_key = :key""")
                .param("tenant", tenantId)
                .param("key", key)
                .query((row, n) -> new Stored(row.getString("request_hash"), row.getString("response")))
                .single();
        if (!stored.hash().equals(requestHash)) {
            throw Problem.conflict("IDEMPOTENCY_CONFLICT", "The command key was used with another payload");
        }
        return Optional.of(read(stored.response()));
    }

    @Override
    public void complete(UUID tenantId, String key, CatalogSnapshot answer) {
        jdbc.sql("""
                        UPDATE command_receipt SET response = CAST(:response AS jsonb)
                        WHERE tenant_id = :tenant AND command_key = :key""")
                .param("response", json.writeValueAsString(answer))
                .param("tenant", tenantId)
                .param("key", key)
                .update();
    }

    private CatalogSnapshot read(String response) {
        JsonNode document = json.readTree(response);
        CatalogEntry entry = json.treeToValue(document.get("entry"), CatalogEntry.class);
        JsonNode revision = document.get("revision");
        Class<? extends Definition> shape = switch (entry.kind()) {
            case SPORT -> Definition.Sport.class;
            case COMPETITION -> Definition.Competition.class;
            case SEASON -> Definition.Season.class;
            case PARTICIPANT -> Definition.Participant.class;
        };
        return new CatalogSnapshot(
                entry,
                new CatalogRevision(
                        revision.get("revision").asInt(),
                        CatalogState.valueOf(revision.get("state").asString()),
                        revision.get("name").asString(),
                        json.treeToValue(revision.get("definition"), shape)));
    }
}

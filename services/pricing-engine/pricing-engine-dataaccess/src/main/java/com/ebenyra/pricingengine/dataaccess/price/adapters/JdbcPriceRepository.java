package com.ebenyra.pricingengine.dataaccess.price.adapters;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.pricingengine.dataaccess.price.entities.PriceBatchRow;
import com.ebenyra.pricingengine.dataaccess.price.mappers.PriceRowMapper;
import com.ebenyra.pricingengine.domain.service.dto.response.Generation;
import com.ebenyra.pricingengine.domain.service.dto.response.PriceBatch;
import com.ebenyra.pricingengine.domain.service.ports.dataaccess.PriceRepository;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/** The batches are kept as written; only the pointer of a market in a profile moves. */
public final class JdbcPriceRepository implements PriceRepository {

    private record Command(String hash, UUID generationId, String refusalKind, String refusalCode) {}

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcPriceRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<Recorded> recorded(Scope scope, String commandKey) {
        return jdbc.sql("""
                        SELECT request_hash, generation_id, refusal_kind, refusal_code FROM price_command
                        WHERE tenant_id = :tenant AND book_id = :book AND command_key = :key""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("key", commandKey)
                .query((row, n) -> new Command(
                        row.getString("request_hash"),
                        row.getObject("generation_id", UUID.class),
                        row.getString("refusal_kind"),
                        row.getString("refusal_code")))
                .optional()
                .map(command -> command.generationId() == null
                        ? new Recorded(command.hash(), null, new Refusal(command.refusalKind(), command.refusalCode()))
                        : new Recorded(
                                command.hash(),
                                new Generation(
                                        command.generationId(),
                                        batches(command.generationId()),
                                        refusedLines(scope, commandKey)),
                                null));
    }

    @Override
    public boolean refuseKey(
            Scope scope, String commandKey, String requestHash, String actor, String reason, Refusal refusal) {
        return jdbc.sql("""
                        INSERT INTO price_command (tenant_id, book_id, command_key, request_hash, actor, reason,
                            refusal_kind, refusal_code)
                        VALUES (:tenant, :book, :key, :hash, :actor, :reason, :kind, :code)
                        ON CONFLICT DO NOTHING""")
                        .param("tenant", scope.tenantId())
                        .param("book", scope.bookId())
                        .param("key", commandKey)
                        .param("hash", requestHash)
                        .param("actor", actor)
                        .param("reason", reason)
                        .param("kind", refusal.kind())
                        .param("code", refusal.code())
                        .update()
                == 1;
    }

    @Override
    public Optional<Generation> generation(Scope scope, UUID generationId) {
        return jdbc.sql("""
                        SELECT command_key FROM price_command
                        WHERE tenant_id = :tenant AND book_id = :book AND generation_id = :generation""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("generation", generationId)
                .query((row, n) -> row.getString("command_key"))
                .optional()
                .map(key -> new Generation(generationId, batches(generationId), refusedLines(scope, key)));
    }

    private List<PriceBatch> batches(UUID generationId) {
        return jdbc.sql("SELECT content FROM price_batch WHERE generation_id = :generation ORDER BY ordinal")
                .param("generation", generationId)
                .query((row, n) -> read(row.getString("content")))
                .list();
    }

    @Override
    public boolean record(
            Scope scope, String commandKey, String requestHash, UUID generationId, String actor, String reason) {
        return jdbc.sql("""
                        INSERT INTO price_command (tenant_id, book_id, command_key, request_hash, generation_id,
                            actor, reason)
                        VALUES (:tenant, :book, :key, :hash, :generation, :actor, :reason)
                        ON CONFLICT DO NOTHING""")
                        .param("tenant", scope.tenantId())
                        .param("book", scope.bookId())
                        .param("key", commandKey)
                        .param("hash", requestHash)
                        .param("generation", generationId)
                        .param("actor", actor)
                        .param("reason", reason)
                        .update()
                == 1;
    }

    @Override
    public Optional<PriceBatch> current(Scope scope, UUID profileId, UUID marketId) {
        return jdbc.sql("""
                        SELECT b.content FROM price_pointer p
                        JOIN price_batch b USING (tenant_id, book_id, profile_id, market_id, version)
                        WHERE p.tenant_id = :tenant AND p.book_id = :book AND p.profile_id = :profile
                            AND p.market_id = :market""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("profile", profileId)
                .param("market", marketId)
                .query((row, n) -> read(row.getString("content")))
                .optional();
    }

    @Override
    public boolean append(Scope scope, PriceBatch batch, long expectedVersion) {
        String move = expectedVersion == 0 ? """
                        INSERT INTO price_pointer (tenant_id, book_id, profile_id, market_id, version)
                        VALUES (:tenant, :book, :profile, :market, :version)
                        ON CONFLICT DO NOTHING""" : """
                        UPDATE price_pointer SET version = :version
                        WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile
                            AND market_id = :market AND version = :expected""";
        JdbcClient.StatementSpec pointer = jdbc.sql(move)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("profile", batch.profileId())
                .param("market", batch.marketId())
                .param("version", batch.version());
        if (expectedVersion != 0) {
            pointer = pointer.param("expected", expectedVersion);
        }
        if (pointer.update() != 1) {
            return false;
        }
        jdbc.sql("""
                        INSERT INTO price_batch (tenant_id, book_id, profile_id, market_id, version, generation_id,
                            content)
                        VALUES (:tenant, :book, :profile, :market, :version, :generation, CAST(:content AS json))""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("profile", batch.profileId())
                .param("market", batch.marketId())
                .param("version", batch.version())
                .param("generation", batch.generationId())
                .param("content", json.writeValueAsString(PriceRowMapper.row(batch)))
                .update();
        return true;
    }

    @Override
    public Optional<PriceBatch> version(Scope scope, UUID profileId, UUID marketId, long version) {
        return history(scope, profileId, marketId, version - 1, 1).stream()
                .filter(batch -> batch.version() == version)
                .findFirst();
    }

    @Override
    public List<PriceBatch> history(Scope scope, UUID profileId, UUID marketId, long after, int limit) {
        return jdbc.sql("""
                        SELECT content FROM price_batch
                        WHERE tenant_id = :tenant AND book_id = :book AND profile_id = :profile
                            AND market_id = :market AND version > :after
                        ORDER BY version LIMIT :limit""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("profile", profileId)
                .param("market", marketId)
                .param("after", after)
                .param("limit", limit)
                .query((row, n) -> read(row.getString("content")))
                .list();
    }

    @Override
    public boolean refused(Scope scope, UUID refusalId, String commandKey, UUID marketId, String actor, String code) {
        return jdbc.sql("""
                        INSERT INTO price_refusal (id, tenant_id, book_id, command_key, market_id, actor, code)
                        VALUES (:id, :tenant, :book, :key, :market, :actor, :code)
                        ON CONFLICT DO NOTHING""")
                        .param("id", refusalId)
                        .param("tenant", scope.tenantId())
                        .param("book", scope.bookId())
                        .param("key", commandKey)
                        .param("market", marketId, java.sql.Types.OTHER)
                        .param("actor", actor)
                        .param("code", code)
                        .update()
                == 1;
    }

    /** The lines that a calculation left out; a command that wrote a generation has no other refusals. */
    private List<Generation.Refused> refusedLines(Scope scope, String commandKey) {
        return jdbc
                .sql("""
                        SELECT market_id, code FROM price_refusal
                        WHERE tenant_id = :tenant AND book_id = :book AND command_key = :key
                            AND market_id IS NOT NULL""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("key", commandKey)
                .query((row, n) ->
                        new Generation.Refused(row.getObject("market_id", UUID.class), row.getString("code")))
                .list()
                .stream()
                // The order of the first answer, which is not the byte order of the database.
                .sorted(Comparator.comparing(Generation.Refused::marketId))
                .toList();
    }

    private PriceBatch read(String content) {
        return PriceRowMapper.batch(json.readValue(content, PriceBatchRow.class));
    }
}

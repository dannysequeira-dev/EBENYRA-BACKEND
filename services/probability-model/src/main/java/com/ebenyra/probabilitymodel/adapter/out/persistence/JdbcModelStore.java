package com.ebenyra.probabilitymodel.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.probabilitymodel.application.port.ModelStore;
import com.ebenyra.probabilitymodel.domain.Coverage;
import com.ebenyra.probabilitymodel.domain.Distribution;
import com.ebenyra.probabilitymodel.domain.Model;
import com.ebenyra.probabilitymodel.domain.ModelVersion;
import com.ebenyra.probabilitymodel.domain.VersionState;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class JdbcModelStore implements ModelStore {

    private static final String VERSION = """
            SELECT v.id, v.model_id, v.number, v.state, v.revision, v.coverage, v.distribution, v.assumptions,
                v.source, v.artifact_hash
            FROM model_version v JOIN model m ON m.id = v.model_id
            WHERE m.tenant_id = :tenant AND m.book_id = :book AND v.model_id = :model AND v.number = :number""";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcModelStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void insert(Scope scope, Model model, String actor) {
        jdbc.sql("""
                        INSERT INTO model (id, tenant_id, book_id, name, latest_version, created_by)
                        VALUES (:id, :tenant, :book, :name, :latest, :actor)""")
                .param("id", model.id())
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("name", model.name())
                .param("latest", model.latestVersion())
                .param("actor", actor)
                .update();
    }

    @Override
    public Optional<Model> lock(Scope scope, UUID modelId) {
        return jdbc.sql("""
                        SELECT id, name, latest_version FROM model
                        WHERE tenant_id = :tenant AND book_id = :book AND id = :id FOR UPDATE""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("id", modelId)
                .query((row, n) ->
                        new Model(row.getObject("id", UUID.class), row.getString("name"), row.getInt("latest_version")))
                .optional();
    }

    @Override
    public void advance(Scope scope, Model model) {
        jdbc.sql("""
                        UPDATE model SET latest_version = :latest
                        WHERE tenant_id = :tenant AND book_id = :book AND id = :id""")
                .param("latest", model.latestVersion())
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("id", model.id())
                .update();
    }

    @Override
    public void insert(Scope scope, ModelVersion version) {
        jdbc.sql("""
                        INSERT INTO model_version (id, model_id, number, state, revision, coverage, distribution,
                            assumptions, source, artifact_hash)
                        VALUES (:id, :model, :number, :state, :revision, CAST(:coverage AS json),
                            CAST(:distribution AS json), :assumptions, :source, :hash)""")
                .param("id", version.id())
                .param("model", version.modelId())
                .param("number", version.number())
                .param("state", version.state().name())
                .param("revision", version.revision())
                .param("coverage", json.writeValueAsString(version.coverage()))
                .param("distribution", json.writeValueAsString(version.distribution()))
                .param("assumptions", version.assumptions())
                .param("source", version.source())
                .param("hash", version.artifactHash())
                .update();
    }

    @Override
    public Optional<ModelVersion> find(Scope scope, UUID modelId, int number) {
        return version(VERSION, scope, modelId, number);
    }

    @Override
    public List<Integer> approved(Scope scope, UUID modelId) {
        return jdbc.sql("""
                        SELECT v.number FROM model_version v JOIN model m ON m.id = v.model_id
                        WHERE m.tenant_id = :tenant AND m.book_id = :book AND m.id = :model AND v.state = 'APPROVED'
                        ORDER BY v.number DESC""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("model", modelId)
                .query((row, n) -> row.getInt("number"))
                .list();
    }

    @Override
    public Optional<ModelVersion> lock(Scope scope, UUID modelId, int number) {
        return version(VERSION + " FOR UPDATE OF v", scope, modelId, number);
    }

    @Override
    public void move(Scope scope, ModelVersion version) {
        jdbc.sql("UPDATE model_version SET state = :state, revision = :revision WHERE id = :id")
                .param("state", version.state().name())
                .param("revision", version.revision())
                .param("id", version.id())
                .update();
    }

    @Override
    public void record(ModelVersion version, String action, String actor, String reason) {
        jdbc.sql("""
                        INSERT INTO model_history (version_id, revision, action, actor, reason)
                        VALUES (:version, :revision, :action, :actor, :reason)""")
                .param("version", version.id())
                .param("revision", version.revision())
                .param("action", action)
                .param("actor", actor)
                .param("reason", reason)
                .update();
    }

    @Override
    public List<Entry> history(UUID versionId, long afterRevision, int limit) {
        return jdbc.sql("""
                        SELECT revision, action, actor, reason, recorded_at FROM model_history
                        WHERE version_id = :version AND revision > :after ORDER BY revision LIMIT :limit""")
                .param("version", versionId)
                .param("after", afterRevision)
                .param("limit", limit)
                .query((row, n) -> new Entry(
                        row.getLong("revision"),
                        row.getString("action"),
                        row.getString("actor"),
                        row.getString("reason"),
                        row.getObject("recorded_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    private Optional<ModelVersion> version(String sql, Scope scope, UUID modelId, int number) {
        return jdbc.sql(sql)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("model", modelId)
                .param("number", number)
                .query((row, n) -> read(row))
                .optional();
    }

    private ModelVersion read(ResultSet row) throws SQLException {
        return new ModelVersion(
                row.getObject("id", UUID.class),
                row.getObject("model_id", UUID.class),
                row.getInt("number"),
                VersionState.valueOf(row.getString("state")),
                row.getLong("revision"),
                json.readValue(row.getString("coverage"), Coverage.class),
                json.readValue(row.getString("distribution"), Distribution.class),
                row.getString("assumptions"),
                row.getString("source"),
                row.getString("artifact_hash"));
    }
}

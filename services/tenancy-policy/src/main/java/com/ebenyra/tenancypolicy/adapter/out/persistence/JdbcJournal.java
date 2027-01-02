package com.ebenyra.tenancypolicy.adapter.out.persistence;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.tenancypolicy.application.port.Journal;
import com.ebenyra.tenancypolicy.domain.Principal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Receipts, facts, audit records and the directory, on the connection of the transaction of the change. */
@Repository
public class JdbcJournal implements Journal {

    private record Claimed(String hash, String response) {}

    private static final TypeReference<Map<String, String>> TEXTS = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcJournal(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<Stored> claim(String scope, UUID tenantId, String key, String requestHash) {
        int claimed = jdbc.sql("""
                        INSERT INTO command_receipt (scope, tenant_id, command_key, request_hash)
                        VALUES (:scope, :tenant, :key, :hash)
                        ON CONFLICT DO NOTHING""")
                .param("scope", scope)
                .param("tenant", tenantId, Types.OTHER)
                .param("key", key)
                .param("hash", requestHash)
                .update();
        if (claimed == 1) {
            return Optional.empty();
        }
        Claimed earlier = jdbc.sql("""
                        SELECT request_hash, response::text AS response FROM command_receipt
                        WHERE scope = :scope AND command_key = :key""")
                .param("scope", scope)
                .param("key", key)
                .query((row, n) -> new Claimed(row.getString("request_hash"), row.getString("response")))
                .single();
        if (!earlier.hash().equals(requestHash)) {
            throw Problem.conflict("IDEMPOTENCY_CONFLICT", "The command key was used with another payload");
        }
        return Optional.of(json.readValue(earlier.response(), Stored.class));
    }

    @Override
    public void complete(String scope, String key, Stored answer) {
        jdbc.sql("""
                        UPDATE command_receipt SET response = CAST(:response AS jsonb)
                        WHERE scope = :scope AND command_key = :key""")
                .param("response", json.writeValueAsString(answer))
                .param("scope", scope)
                .param("key", key)
                .update();
    }

    @Override
    public void fact(Fact fact, String actor, String causation) {
        String owner = fact.tenantId() == null ? "platform" : fact.tenantId().toString();
        String payload = json.writeValueAsString(fact.payload());
        // The command holds the epoch: after a restore the same version of an aggregate is another fact.
        long epoch = jdbc.sql("SELECT epoch FROM security_epoch WHERE id = 1")
                .query(Long.class)
                .single();
        jdbc.sql("""
                        INSERT INTO outbox_event (event_id, event_type, schema_version, aggregate_type, aggregate_id,
                            aggregate_version, tenant_id, correlation_id, causation_id, trace_id, actor, producer,
                            payload, payload_hash)
                        VALUES (:id, :type, 1, :aggregateType, :aggregate, :version, :tenant, :correlation, :causation,
                            :trace, :actor, 'tenancy-policy', CAST(:payload AS json), :hash)""")
                .param(
                        "id",
                        DerivedId.of(
                                "tenancy-policy-fact/1",
                                "tenancy-policy",
                                owner,
                                fact.aggregateType(),
                                fact.aggregateId(),
                                fact.type(),
                                fact.aggregateVersion(),
                                epoch))
                .param("type", fact.type())
                .param("aggregateType", fact.aggregateType())
                .param("aggregate", fact.aggregateId())
                .param("version", fact.aggregateVersion())
                .param("tenant", fact.tenantId(), Types.OTHER)
                .param("correlation", MDC.get(CorrelationFilter.MDC_KEY), Types.VARCHAR)
                .param("causation", causation)
                .param("trace", MDC.get("traceId"), Types.VARCHAR)
                .param("actor", actor)
                .param("payload", payload)
                .param("hash", RequestHash.of(payload))
                .update();
    }

    @Override
    public void audit(UUID tenantId, Principal actor, String operation, String reason, Map<String, String> outcome) {
        var origin = actor.origin();
        jdbc.sql("""
                        INSERT INTO audit_record (tenant_id, actor, operation, reason, outcome, scope_kind, workload,
                            decision_id, grant_version)
                        VALUES (:tenant, :actor, :operation, :reason, CAST(:outcome AS jsonb), :kind, :workload,
                            :decision, :grants)""")
                .param("tenant", tenantId, Types.OTHER)
                .param("actor", actor.name())
                .param("kind", actor.kind().name())
                .param("workload", origin.workload())
                .param("decision", origin.decisionId())
                .param("grants", origin.grantVersion())
                .param("operation", operation)
                .param("reason", reason)
                .param("outcome", json.writeValueAsString(outcome))
                .update();
    }

    @Override
    public Head head() {
        return head("");
    }

    @Override
    public Head lockHead() {
        return head(" FOR UPDATE");
    }

    private Head head(String lock) {
        return jdbc.sql("SELECT epoch, position, digest FROM directory_head WHERE id = 1" + lock)
                .query((row, n) -> new Head(row.getLong("epoch"), row.getLong("position"), row.getString("digest")))
                .single();
    }

    @Override
    public void startEpoch(long epoch, String origin) {
        jdbc.sql("UPDATE directory_head SET epoch = :epoch, position = 0, digest = :digest WHERE id = 1")
                .param("epoch", epoch)
                .param("digest", origin)
                .update();
    }

    @Override
    public void append(Head after, List<Appended> records) {
        List<Map<String, Object>> rows = new ArrayList<>(records.size());
        for (Appended appended : records) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("position", appended.entry().position());
            row.put("type", appended.entry().recordType());
            row.put("id", appended.entry().recordId());
            row.put("tenant", appended.tenantId());
            row.put("record", appended.entry().record());
            row.put("previous", appended.previousDigest());
            row.put("digest", appended.entry().digest());
            rows.add(row);
        }
        jdbc.sql("""
                        INSERT INTO directory_change (epoch, position, record_type, record_id, tenant_id, record,
                            previous_digest, digest)
                        SELECT :epoch, r.position, r.type, r.id, r.tenant, r.record, r.previous, r.digest
                        FROM json_to_recordset(CAST(:rows AS json)) AS r(position bigint, type text, id uuid,
                            tenant uuid, record json, previous text, digest text)""")
                .param("epoch", after.epoch())
                .param("rows", json.writeValueAsString(rows))
                .update();
        jdbc.sql("UPDATE directory_head SET position = :position, digest = :digest WHERE id = 1")
                .param("position", after.position())
                .param("digest", after.digest())
                .update();
    }

    @Override
    public List<Entry> entries(long epoch, long after, long until, int limit) {
        return jdbc.sql("""
                        SELECT position, record_type, record_id, record::text AS record, digest FROM directory_change
                        WHERE epoch = :epoch AND position > :after AND position <= :until
                        ORDER BY position LIMIT :limit""")
                .param("epoch", epoch)
                .param("after", after)
                .param("until", until)
                .param("limit", limit)
                .query((row, n) -> entry(row))
                .list();
    }

    @Override
    public Optional<String> digestAt(long epoch, long position) {
        return jdbc.sql("SELECT digest FROM directory_change WHERE epoch = :epoch AND position = :position")
                .param("epoch", epoch)
                .param("position", position)
                .query(String.class)
                .optional();
    }

    @Override
    public Optional<Entry> latest(long epoch, String recordType, UUID recordId) {
        return jdbc.sql("""
                        SELECT position, record_type, record_id, record::text AS record, digest FROM directory_change
                        WHERE epoch = :epoch AND record_type = :type AND record_id = :id
                        ORDER BY position DESC LIMIT 1""")
                .param("epoch", epoch)
                .param("type", recordType)
                .param("id", recordId)
                .query((row, n) -> entry(row))
                .optional();
    }

    private Entry entry(ResultSet row) throws SQLException {
        return new Entry(
                row.getLong("position"),
                row.getString("record_type"),
                Sql.uuid(row, "record_id"),
                json.readValue(row.getString("record"), TEXTS),
                row.getString("digest"));
    }
}

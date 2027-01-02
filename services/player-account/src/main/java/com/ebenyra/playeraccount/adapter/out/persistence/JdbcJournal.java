package com.ebenyra.playeraccount.adapter.out.persistence;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.playeraccount.application.port.Journal;
import com.ebenyra.playeraccount.domain.Principal;
import java.sql.Types;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** Receipts, facts and audit records, on the connection of the transaction of the change. */
@Repository
public class JdbcJournal implements Journal {

    private static final String PRODUCER = "player-account";

    private record Claimed(String hash, String response) {}

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcJournal(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<Stored> claim(String scope, UUID tenantId, String key, String requestHash) {
        int claimed = jdbc.sql("INSERT INTO command_receipt (scope, tenant_id, command_key, request_hash) "
                        + "VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING")
                .params(scope, tenantId, key, requestHash)
                .update();
        if (claimed == 1) {
            return Optional.empty();
        }
        Claimed earlier = jdbc.sql("SELECT request_hash, response::text AS response FROM command_receipt "
                        + "WHERE scope = ? AND command_key = ?")
                .params(scope, key)
                .query((row, n) -> new Claimed(row.getString("request_hash"), row.getString("response")))
                .single();
        if (!earlier.hash().equals(requestHash)) {
            throw Problem.conflict("IDEMPOTENCY_CONFLICT", "The command key was used with another payload");
        }
        return Optional.of(json.readValue(earlier.response(), Stored.class));
    }

    @Override
    public void complete(String scope, String key, Stored answer) {
        jdbc.sql("UPDATE command_receipt SET response = CAST(? AS jsonb) WHERE scope = ? AND command_key = ?")
                .params(json.writeValueAsString(answer), scope, key)
                .update();
    }

    @Override
    public void fact(Fact fact, String actor) {
        String payload = json.writeValueAsString(fact.payload());
        // The command holds the epoch: after a restore the same version of an aggregate is another fact.
        long epoch = jdbc.sql("SELECT epoch FROM security_epoch WHERE id = 1")
                .query(Long.class)
                .single();
        long position = jdbc.sql("UPDATE account_head SET fact_position = fact_position + 1 WHERE id = 1 "
                        + "RETURNING fact_position")
                .query(Long.class)
                .single();
        UUID id = DerivedId.of(
                "player-account-fact/1",
                PRODUCER,
                fact.tenantId().toString(),
                fact.bookId() == null ? "tenant" : fact.bookId().toString(),
                fact.aggregateType(),
                fact.aggregateId(),
                fact.type(),
                fact.aggregateVersion(),
                epoch);
        jdbc.sql("INSERT INTO outbox_event (position, event_id, event_type, schema_version, aggregate_type, "
                        + "aggregate_id, aggregate_version, tenant_id, book_id, actor, correlation_id, producer, "
                        + "payload, payload_hash, epoch) VALUES (:position, :id, :type, 1, :aggregateType, "
                        + ":aggregate, :version, :tenant, :book, :actor, :correlation, :producer, "
                        + "CAST(:payload AS json), :hash, :epoch)")
                .param("position", position)
                .param("id", id)
                .param("type", fact.type())
                .param("aggregateType", fact.aggregateType())
                .param("aggregate", fact.aggregateId())
                .param("version", fact.aggregateVersion())
                .param("tenant", fact.tenantId())
                .param("book", fact.bookId(), Types.OTHER)
                .param("actor", actor)
                .param("correlation", MDC.get(CorrelationFilter.MDC_KEY), Types.VARCHAR)
                .param("producer", PRODUCER)
                .param("payload", payload)
                .param("hash", RequestHash.of(payload))
                .param("epoch", epoch)
                .update();
    }

    @Override
    public void audit(UUID tenantId, Principal actor, String operation, String reason, String outcome) {
        var origin = actor.origin();
        jdbc.sql("INSERT INTO audit_record (id, tenant_id, actor_kind, actor, operation, reason, outcome, workload, "
                        + "decision_id, grant_version, correlation_id) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        UUID.randomUUID(),
                        tenantId,
                        actor.kind().name(),
                        actor.name(),
                        operation,
                        reason,
                        outcome,
                        origin.workload(),
                        origin.decisionId(),
                        origin.grantVersion(),
                        MDC.get(CorrelationFilter.MDC_KEY))
                .update();
    }

    @Override
    public long factHead() {
        return jdbc.sql("SELECT fact_position FROM account_head WHERE id = 1")
                .query(Long.class)
                .single();
    }

    @Override
    public List<Published> factsAfter(long position, int limit) {
        return jdbc.sql("SELECT position, event_id, event_type, aggregate_id, aggregate_version, tenant_id, book_id, "
                        + "payload::text AS payload, epoch FROM outbox_event WHERE position > ? "
                        + "ORDER BY position LIMIT ?")
                .params(position, limit)
                .query((row, n) -> new Published(
                        row.getLong("position"),
                        Sql.uuid(row, "event_id"),
                        row.getString("event_type"),
                        Sql.uuid(row, "aggregate_id"),
                        row.getLong("aggregate_version"),
                        Sql.uuid(row, "tenant_id"),
                        Sql.uuid(row, "book_id"),
                        row.getString("payload"),
                        row.getLong("epoch")))
                .list();
    }
}

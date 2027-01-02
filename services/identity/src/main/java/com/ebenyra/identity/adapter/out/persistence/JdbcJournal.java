package com.ebenyra.identity.adapter.out.persistence;

import static com.ebenyra.identity.adapter.out.persistence.Sql.time;

import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.Journal;
import com.ebenyra.identity.domain.Canonical;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

public final class JdbcJournal implements Journal {

    private static final String EPOCHS = "SELECT e.epoch, h.opened_epoch, h.imported_epoch, h.restored_position "
            + "FROM security_epoch e, identity_head h WHERE e.id = 1 AND h.id = 1";

    private final JdbcClient db;
    private final JsonMapper json;

    public JdbcJournal(JdbcClient db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    @Override
    public Epochs epochs() {
        return read(EPOCHS);
    }

    @Override
    public Epochs lockEpochs() {
        return read(EPOCHS + " FOR SHARE OF e");
    }

    @Override
    public Epochs lockEpochsForOpening() {
        db.sql("SELECT id FROM security_epoch WHERE id = 1 FOR UPDATE")
                .query(Integer.class)
                .single();
        return epochs();
    }

    private Epochs read(String sql) {
        return db.sql(sql)
                .query((row, index) -> new Epochs(
                        row.getLong("epoch"),
                        row.getLong("opened_epoch"),
                        row.getLong("imported_epoch"),
                        row.getLong("restored_position")))
                .single();
    }

    @Override
    public void opened(long epoch) {
        db.sql("UPDATE identity_head SET opened_epoch = ?, restored_position = fact_position WHERE id = 1")
                .param(epoch)
                .update();
    }

    @Override
    public void imported(long epoch) {
        db.sql("UPDATE identity_head SET imported_epoch = ? WHERE id = 1")
                .param(epoch)
                .update();
    }

    /** The head is locked by the update until the commit, so that positions become visible in commit order. */
    @Override
    public void fact(Fact fact) {
        long position = db.sql("UPDATE identity_head SET fact_position = fact_position + 1 WHERE id = 1 "
                        + "RETURNING fact_position")
                .query(Long.class)
                .single();
        String payload = json.writeValueAsString(new TreeMap<>(fact.payload()));
        // A fact about a subject carries the tenant of its realm, whatever the caller knew; the identifier includes it.
        UUID tenant = fact.tenantId() != null
                ? fact.tenantId()
                : db.sql("SELECT r.tenant_id FROM subject s JOIN realm r ON r.id = s.realm_id WHERE s.id = ?")
                        .param(fact.aggregateId())
                        .query((row, index) -> Optional.ofNullable(row.getObject("tenant_id", UUID.class)))
                        .optional()
                        .flatMap(found -> found)
                        .orElse(null);
        UUID eventId = DerivedId.of(
                "identity-fact/1",
                "identity",
                tenant == null ? "platform" : tenant.toString(),
                fact.aggregateType(),
                fact.aggregateId().toString(),
                fact.type(),
                Long.toString(fact.aggregateVersion()),
                Long.toString(fact.epoch()));
        db.sql("INSERT INTO fact (position, event_id, event_type, aggregate_type, aggregate_id, aggregate_version, "
                        + "tenant_id, actor_kind, actor_id, presenter, payload, payload_hash, epoch, occurred_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        position,
                        eventId,
                        fact.type(),
                        fact.aggregateType(),
                        fact.aggregateId(),
                        fact.aggregateVersion(),
                        tenant,
                        fact.actorKind(),
                        fact.actorId(),
                        fact.presenter(),
                        payload,
                        Digests.sha256Hex(payload),
                        fact.epoch(),
                        time(fact.at()))
                .update();
        chain();
    }

    @Override
    public void seal() {
        db.sql("UPDATE identity_head SET fact_position = fact_position WHERE id = 1")
                .update();
        chain();
    }

    /** ADR-032 point 5: a fact has the number of its position; its digest covers the digest before it. */
    private void chain() {
        long head = chainHead();
        String digest = head == 0
                ? Digests.sha256Hex("ebenyra-security/1")
                : chainDigest(head).orElseThrow();
        for (Stored fact : factsAfter(head, 10_000)) {
            digest = Canonical.chain(
                    digest,
                    fact.epoch(),
                    fact.position(),
                    fact.type(),
                    fact.aggregateId().toString(),
                    Map.of(
                            "eventId", fact.eventId().toString(),
                            "payloadHash", Digests.sha256Hex(fact.payload())));
            db.sql("INSERT INTO security_chain (position, epoch, digest) VALUES (?, ?, ?)")
                    .params(fact.position(), fact.epoch(), digest)
                    .update();
        }
    }

    @Override
    public long chainHead() {
        return db.sql("SELECT coalesce(max(position), 0) FROM security_chain")
                .query(Long.class)
                .single();
    }

    @Override
    public Optional<String> chainDigest(long number) {
        return db.sql("SELECT digest FROM security_chain WHERE position = ?")
                .param(number)
                .query(String.class)
                .optional();
    }

    @Override
    public List<Stored> factsAfter(long position, int limit) {
        return db.sql("SELECT position, event_id, event_type, aggregate_type, aggregate_id, aggregate_version, "
                        + "tenant_id, actor_kind, actor_id, presenter, payload, epoch, occurred_at FROM fact "
                        + "WHERE position > ? ORDER BY position LIMIT ?")
                .params(position, limit)
                .query((row, index) -> new Stored(
                        row.getLong("position"),
                        row.getObject("event_id", UUID.class),
                        row.getString("event_type"),
                        row.getString("aggregate_type"),
                        row.getObject("aggregate_id", UUID.class),
                        row.getLong("aggregate_version"),
                        row.getObject("tenant_id", UUID.class),
                        row.getString("actor_kind"),
                        row.getString("actor_id"),
                        row.getString("presenter"),
                        row.getString("payload"),
                        row.getLong("epoch"),
                        Sql.instant(row, "occurred_at")))
                .list();
    }

    @Override
    public long factHead() {
        return db.sql("SELECT fact_position FROM identity_head WHERE id = 1")
                .query(Long.class)
                .single();
    }

    @Override
    public void audit(Audit audit) {
        db.sql("INSERT INTO auth_audit (id, at, actor_kind, actor_id, presenter, realm_id, target, operation, "
                        + "outcome, reason_code, epoch, correlation, source, tenant_id) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, "
                        + "(SELECT tenant_id FROM realm WHERE id = ?::uuid))")
                .params(
                        UUID.randomUUID(),
                        time(audit.at()),
                        audit.actorKind(),
                        audit.actorId(),
                        audit.presenter(),
                        audit.realmId(),
                        audit.target(),
                        audit.operation(),
                        audit.done() ? "DONE" : "REFUSED",
                        audit.reason(),
                        audit.epoch(),
                        audit.correlation(),
                        audit.source(),
                        audit.realmId())
                .update();
    }
}

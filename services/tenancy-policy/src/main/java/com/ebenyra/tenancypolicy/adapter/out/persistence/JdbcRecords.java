package com.ebenyra.tenancypolicy.adapter.out.persistence;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.tenancypolicy.application.port.Records;
import com.ebenyra.tenancypolicy.domain.BookState;
import com.ebenyra.tenancypolicy.domain.ChangeAction;
import com.ebenyra.tenancypolicy.domain.ChangeRequest;
import com.ebenyra.tenancypolicy.domain.PartyState;
import com.ebenyra.tenancypolicy.domain.Principal;
import com.ebenyra.tenancypolicy.domain.TenantState;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Intervals, lists, fences and changes by SQL, on the connection of the ORM transaction. */
@Repository
public class JdbcRecords implements Records {

    private static final TypeReference<Map<String, String>> TEXTS = new TypeReference<>() {};
    private static final TypeReference<Map<String, Boolean>> FLAGS = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcRecords(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public List<BookView> bookViews(List<UUID> bookIds, Instant at) {
        if (bookIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT b.tenant_id, b.id, b.state, b.version, b.confirmed_epoch, b.realm_id,
                            t.state AS tenant_state, t.confirmed_epoch AS tenant_epoch, a.operator_id,
                            o.state AS operator_state, j.jurisdiction, f.version AS fence_version,
                            f.state AS fence_state,
                            (SELECT coalesce(json_object_agg(p.product, p.declared), CAST('{}' AS json))::text
                                FROM book_product p WHERE p.book_id = b.id) AS products
                        FROM book b
                        JOIN tenant t ON t.id = b.tenant_id
                        JOIN book_fence f ON f.book_id = b.id
                        LEFT JOIN operator_assignment a ON a.book_id = b.id AND a.valid_from <= :at
                            AND (a.valid_to IS NULL OR a.valid_to > :at)
                        LEFT JOIN operator o ON o.id = a.operator_id
                        LEFT JOIN jurisdiction_binding j ON j.book_id = b.id AND j.valid_from <= :at
                            AND (j.valid_to IS NULL OR j.valid_to > :at)
                        WHERE b.id IN (:ids)
                        ORDER BY b.id""")
                .param("ids", bookIds)
                .param("at", Sql.at(at))
                .query((row, n) -> {
                    String operatorState = row.getString("operator_state");
                    return new BookView(
                            Sql.uuid(row, "tenant_id"),
                            Sql.uuid(row, "id"),
                            BookState.valueOf(row.getString("state")),
                            row.getLong("version"),
                            row.getLong("confirmed_epoch"),
                            Sql.uuid(row, "realm_id"),
                            TenantState.valueOf(row.getString("tenant_state")),
                            row.getLong("tenant_epoch"),
                            Sql.uuid(row, "operator_id"),
                            operatorState == null ? null : PartyState.valueOf(operatorState),
                            row.getString("jurisdiction"),
                            row.getLong("fence_version"),
                            row.getString("fence_state"),
                            json.readValue(row.getString("products"), FLAGS));
                })
                .list();
    }

    @Override
    public BookCounts bookCounts(UUID tenantId) {
        return jdbc.sql("SELECT count(*) FILTER (WHERE tenant_id = :tenant) AS own, count(*) AS total FROM book")
                .param("tenant", tenantId)
                .query((row, n) -> new BookCounts(row.getLong("own"), row.getLong("total")))
                .single();
    }

    @Override
    public Optional<UUID> operatorAt(UUID bookId, Instant at) {
        return jdbc.sql("""
                        SELECT operator_id FROM operator_assignment
                        WHERE book_id = :book AND valid_from <= :at AND (valid_to IS NULL OR valid_to > :at)""")
                .param("book", bookId)
                .param("at", Sql.at(at))
                .query(UUID.class)
                .optional();
    }

    @Override
    public void assignOperator(UUID tenantId, UUID bookId, UUID operatorId, Instant at, String actor) {
        jdbc.sql("UPDATE operator_assignment SET valid_to = :at WHERE book_id = :book AND valid_to IS NULL")
                .param("at", Sql.at(at))
                .param("book", bookId)
                .update();
        jdbc.sql("""
                        INSERT INTO operator_assignment (id, tenant_id, book_id, operator_id, valid_from, recorded_by)
                        VALUES (:id, :tenant, :book, :operator, :at, :actor)""")
                .param("id", UUID.randomUUID())
                .param("tenant", tenantId)
                .param("book", bookId)
                .param("operator", operatorId)
                .param("at", Sql.at(at))
                .param("actor", actor)
                .update();
    }

    @Override
    public Optional<String> jurisdictionAt(UUID bookId, Instant at) {
        return jdbc.sql("""
                        SELECT jurisdiction FROM jurisdiction_binding
                        WHERE book_id = :book AND valid_from <= :at AND (valid_to IS NULL OR valid_to > :at)""")
                .param("book", bookId)
                .param("at", Sql.at(at))
                .query(String.class)
                .optional();
    }

    @Override
    public void bindJurisdiction(UUID tenantId, UUID bookId, String jurisdiction, Instant at, String actor) {
        jdbc.sql("UPDATE jurisdiction_binding SET valid_to = :at WHERE book_id = :book AND valid_to IS NULL")
                .param("at", Sql.at(at))
                .param("book", bookId)
                .update();
        jdbc.sql("""
                        INSERT INTO jurisdiction_binding (id, tenant_id, book_id, jurisdiction, valid_from, recorded_by)
                        VALUES (:id, :tenant, :book, :jurisdiction, :at, :actor)""")
                .param("id", UUID.randomUUID())
                .param("tenant", tenantId)
                .param("book", bookId)
                .param("jurisdiction", jurisdiction)
                .param("at", Sql.at(at))
                .param("actor", actor)
                .update();
    }

    @Override
    public Optional<UUID> realm(UUID tenantId) {
        return jdbc.sql("SELECT realm_id FROM realm_reference WHERE tenant_id = :tenant")
                .param("tenant", tenantId)
                .query(UUID.class)
                .optional();
    }

    @Override
    public void addRealm(UUID tenantId, UUID realmId) {
        jdbc.sql("INSERT INTO realm_reference (tenant_id, realm_id) VALUES (:tenant, :realm)")
                .param("tenant", tenantId)
                .param("realm", realmId)
                .update();
    }

    @Override
    public Map<String, Boolean> products(UUID bookId) {
        Map<String, Boolean> products = new LinkedHashMap<>();
        jdbc.sql("SELECT product, declared FROM book_product WHERE book_id = :book ORDER BY product")
                .param("book", bookId)
                .query(row -> {
                    products.put(row.getString("product"), row.getBoolean("declared"));
                });
        return products;
    }

    @Override
    public void declareProducts(UUID tenantId, UUID bookId, Map<String, Boolean> products) {
        products.forEach((product, declared) -> jdbc.sql("""
                        INSERT INTO book_product (tenant_id, book_id, product, declared)
                        VALUES (:tenant, :book, :product, :declared)
                        ON CONFLICT (book_id, product) DO UPDATE SET declared = excluded.declared""")
                .param("tenant", tenantId)
                .param("book", bookId)
                .param("product", product)
                .param("declared", declared)
                .update());
    }

    @Override
    public void attest(UUID tenantId, UUID bookId, String workload, String revision, String actor, long epoch) {
        jdbc.sql("""
                        INSERT INTO scope_rollout (id, tenant_id, book_id, workload, configuration_revision,
                            attested_by, epoch)
                        VALUES (:id, :tenant, :book, :workload, :revision, :actor, :epoch)""")
                .param("id", UUID.randomUUID())
                .param("tenant", tenantId)
                .param("book", bookId)
                .param("workload", workload)
                .param("revision", revision)
                .param("actor", actor)
                .param("epoch", epoch)
                .update();
    }

    @Override
    public Set<String> attested(UUID bookId, long epoch) {
        return new LinkedHashSet<>(
                jdbc.sql("SELECT DISTINCT workload FROM scope_rollout WHERE book_id = :book AND epoch = :epoch")
                        .param("book", bookId)
                        .param("epoch", epoch)
                        .query(String.class)
                        .list());
    }

    @Override
    public void addCapitalPool(UUID tenantId, UUID id, String name) {
        try {
            jdbc.sql("INSERT INTO capital_pool (id, tenant_id, name) VALUES (:id, :tenant, :name)")
                    .param("id", id)
                    .param("tenant", tenantId)
                    .param("name", name)
                    .update();
        } catch (DuplicateKeyException taken) {
            throw Problem.conflict("ALREADY_EXISTS", "The identifier is already used");
        }
    }

    @Override
    public List<UUID> tenants() {
        return jdbc.sql("SELECT id FROM tenant ORDER BY id").query(UUID.class).list();
    }

    @Override
    public List<Owned> operators() {
        return owned("SELECT tenant_id, id FROM operator ORDER BY id", null);
    }

    @Override
    public List<Owned> brands() {
        return owned("SELECT tenant_id, id FROM brand ORDER BY id", null);
    }

    @Override
    public List<Owned> domains() {
        return owned("SELECT tenant_id, id FROM domain_binding ORDER BY id", null);
    }

    @Override
    public List<Owned> books() {
        return owned("SELECT tenant_id, id FROM book ORDER BY id", null);
    }

    @Override
    public List<Owned> booksOfTenant(UUID tenantId) {
        return owned("SELECT tenant_id, id FROM book WHERE tenant_id = :of ORDER BY id", tenantId);
    }

    @Override
    public List<Owned> booksOfOperator(UUID operatorId) {
        return owned("""
                SELECT tenant_id, book_id AS id FROM operator_assignment
                WHERE operator_id = :of AND valid_to IS NULL ORDER BY book_id""", operatorId);
    }

    @Override
    public List<Owned> booksOfJurisdiction(String jurisdiction) {
        return owned("""
                SELECT tenant_id, book_id AS id FROM jurisdiction_binding
                WHERE jurisdiction = :of AND valid_to IS NULL ORDER BY book_id""", jurisdiction);
    }

    private List<Owned> owned(String select, Object of) {
        var statement = jdbc.sql(select);
        if (of != null) {
            statement = statement.param("of", of);
        }
        return statement
                .query((row, n) -> new Owned(Sql.uuid(row, "tenant_id"), Sql.uuid(row, "id")))
                .list();
    }

    @Override
    public boolean allBooksClosed(UUID tenantId) {
        return jdbc.sql("SELECT NOT EXISTS (SELECT 1 FROM book WHERE tenant_id = :tenant AND state <> 'CLOSED')")
                .param("tenant", tenantId)
                .query(Boolean.class)
                .single();
    }

    @Override
    public Optional<Fence> fence(UUID tenantId, UUID bookId) {
        return jdbc.sql("""
                        SELECT epoch, version, state FROM book_fence
                        WHERE book_id = :book AND tenant_id = :tenant""")
                .param("book", bookId)
                .param("tenant", tenantId)
                .query((row, n) -> new Fence(
                        tenantId, bookId, row.getLong("epoch"), row.getLong("version"), row.getString("state")))
                .optional();
    }

    @Override
    public void addFence(Fence fence) {
        jdbc.sql("""
                        INSERT INTO book_fence (book_id, tenant_id, epoch, version, state)
                        VALUES (:book, :tenant, :epoch, :version, :state)""")
                .param("book", fence.bookId())
                .param("tenant", fence.tenantId())
                .param("epoch", fence.epoch())
                .param("version", fence.version())
                .param("state", fence.state())
                .update();
    }

    @Override
    public void moveFences(List<Fence> fences) {
        List<Map<String, Object>> rows = fences.stream()
                .map(fence -> Map.<String, Object>of(
                        "book", fence.bookId(),
                        "epoch", fence.epoch(),
                        "version", fence.version(),
                        "state", fence.state()))
                .toList();
        jdbc.sql("""
                        UPDATE book_fence f SET epoch = r.epoch, version = r.version, state = r.state,
                            changed_at = clock_timestamp()
                        FROM json_to_recordset(CAST(:rows AS json)) AS r(book uuid, epoch bigint, version bigint,
                            state text)
                        WHERE f.book_id = r.book""").param("rows", json.writeValueAsString(rows)).update();
    }

    @Override
    public boolean hostHeld(String host, UUID tenantId, Instant cooledAfter, boolean claiming) {
        // An unverified claim of another tenant holds nothing: it proves no control of the name.
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM domain_binding
                            WHERE host = :host AND (
                                (tenant_id <> :tenant AND (state IN ('VERIFIED', 'FAILING')
                                    OR (state = 'RELEASED' AND verified_at IS NOT NULL AND released_at > :cooled)))
                                OR (:claiming AND tenant_id = :tenant AND state <> 'RELEASED')))""")
                .param("host", host)
                .param("cooled", Sql.at(cooledAfter))
                .param("tenant", tenantId)
                .param("claiming", claiming)
                .query(Boolean.class)
                .single();
    }

    @Override
    public List<Owned> domainsDue(Instant checkedBefore, Instant claimedBefore, int limit) {
        return jdbc.sql("""
                        SELECT tenant_id, id FROM domain_binding
                        WHERE (state IN ('VERIFIED', 'FAILING')
                                AND (last_checked_at IS NULL OR last_checked_at < :before
                                    OR no_answer_since IS NOT NULL))
                            OR (state = 'PENDING_PROOF' AND claimed_at < :claimed)
                        ORDER BY last_checked_at NULLS FIRST LIMIT :limit""")
                .param("before", Sql.at(checkedBefore))
                .param("claimed", Sql.at(claimedBefore))
                .param("limit", limit)
                .query((row, n) -> new Owned(Sql.uuid(row, "tenant_id"), Sql.uuid(row, "id")))
                .list();
    }

    @Override
    public boolean claimExpired(UUID bindingId, Instant claimedBefore) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM domain_binding
                            WHERE id = :id AND state = 'PENDING_PROOF' AND claimed_at < :claimed)""")
                .param("id", bindingId)
                .param("claimed", Sql.at(claimedBefore))
                .query(Boolean.class)
                .single();
    }

    @Override
    public long failingDomains() {
        return jdbc.sql("SELECT count(*) FROM domain_binding WHERE state = 'FAILING'")
                .query(Long.class)
                .single();
    }

    @Override
    public void add(ChangeRequest request, String reason, Principal.Origin origin) {
        jdbc.sql("""
                        INSERT INTO change_request (id, tenant_id, book_id, action, content, digest, requester, reason,
                            state, epoch, expires_at, requester_scope_kind, requester_workload,
                            requester_decision_id)
                        VALUES (:id, :tenant, :book, :action, CAST(:content AS jsonb), :digest, :requester, :reason,
                            :state, :epoch, :expires, :kind, :workload, :decision)""")
                .param("kind", request.requesterScope())
                .param("workload", origin.workload())
                .param("decision", origin.decisionId())
                .param("id", request.id())
                .param("tenant", request.tenantId(), java.sql.Types.OTHER)
                .param("book", request.bookId(), java.sql.Types.OTHER)
                .param("action", request.action().name())
                .param("content", json.writeValueAsString(request.content()))
                .param("digest", request.digest())
                .param("requester", request.requester())
                .param("reason", reason)
                .param("state", request.state())
                .param("epoch", request.epoch())
                .param("expires", Sql.at(request.expiresAt()))
                .update();
    }

    @Override
    public Optional<ChangeRequest> change(UUID id) {
        return read(id, "");
    }

    @Override
    public Optional<ChangeRequest> lockChange(UUID id) {
        return read(id, " FOR UPDATE");
    }

    private Optional<ChangeRequest> read(UUID id, String lock) {
        return jdbc.sql("""
                        SELECT tenant_id, book_id, action, content::text AS content, digest, requester, state, epoch,
                            expires_at, requester_scope_kind
                        FROM change_request WHERE id = :id""" + lock)
                .param("id", id)
                .query((row, n) -> new ChangeRequest(
                        id,
                        Sql.uuid(row, "tenant_id"),
                        Sql.uuid(row, "book_id"),
                        ChangeAction.valueOf(row.getString("action")),
                        json.readValue(row.getString("content"), TEXTS),
                        row.getString("digest"),
                        row.getString("requester"),
                        row.getString("state"),
                        row.getLong("epoch"),
                        Sql.instant(row, "expires_at"),
                        row.getString("requester_scope_kind")))
                .optional();
    }

    @Override
    public void decide(
            ChangeRequest request, boolean approve, Principal approver, String reason, UUID requesterDecision) {
        jdbc.sql("UPDATE change_request SET state = :state WHERE id = :id")
                .param("state", approve ? "APPROVED" : "REJECTED")
                .param("id", request.id())
                .update();
        jdbc.sql("""
                        INSERT INTO change_decision (change_id, tenant_id, decision, requester, approver, digest,
                            reason, approver_workload, approver_decision_id, requester_authority_id)
                        VALUES (:id, :tenant, :decision, :requester, :approver, :digest, :reason, :workload, :own,
                            :authority)""")
                .param("workload", approver.origin().workload())
                .param("own", approver.origin().decisionId())
                .param("authority", requesterDecision, java.sql.Types.OTHER)
                .param("id", request.id())
                .param("tenant", request.tenantId(), java.sql.Types.OTHER)
                .param("decision", approve ? "APPROVE" : "REJECT")
                .param("requester", request.requester())
                .param("approver", approver.name())
                .param("digest", request.digest())
                .param("reason", reason)
                .update();
    }
}

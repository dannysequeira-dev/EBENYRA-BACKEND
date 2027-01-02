package com.ebenyra.identity.adapter.out.persistence;

import static com.ebenyra.identity.adapter.out.persistence.Sql.instant;
import static com.ebenyra.identity.adapter.out.persistence.Sql.time;

import com.ebenyra.identity.application.port.Access;
import com.ebenyra.identity.domain.Grant;
import com.ebenyra.identity.domain.Permission;
import com.ebenyra.identity.domain.Restriction;
import com.ebenyra.identity.domain.ScopeKind;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcAccess implements Access {

    /** The head of the platform in tenant_access. */
    private static final UUID PLATFORM = new UUID(0, 0);

    private final JdbcClient db;

    public JdbcAccess(JdbcClient db) {
        this.db = db;
    }

    @Override
    public Map<String, Permission> catalog(List<String> names) {
        Map<String, Permission> catalog = new LinkedHashMap<>();
        if (!names.isEmpty()) {
            db.sql("SELECT * FROM permission WHERE name IN (:names)")
                    .param("names", names)
                    .query(JdbcAccess::permission)
                    .list()
                    .forEach(permission -> catalog.put(permission.name(), permission));
        }
        return catalog;
    }

    @Override
    public List<Grant> grants(UUID subjectId) {
        return db.sql("SELECT g.scope_kind, g.tenant_id, g.book_id, g.operator_id, g.expires_at, g.confirmed, "
                        + "g.attested_epoch, r.independent, (SELECT string_agg(p.permission, ',') FROM role_permission p "
                        + "WHERE p.role_id = g.role_id AND p.version = g.role_version AND p.usable) AS usable, "
                        + "(SELECT string_agg(p.permission, ',') FROM role_permission p "
                        + "WHERE p.role_id = g.role_id AND p.version = g.role_version AND p.delegable) AS delegable "
                        + "FROM access_grant g JOIN access_role r ON r.id = g.role_id "
                        + "JOIN role_version v ON v.role_id = g.role_id AND v.version = g.role_version "
                        + "WHERE g.subject_id = ? AND g.revoked_at IS NULL AND v.withdrawn_at IS NULL "
                        + "AND (r.system OR r.tenant_id IS NOT DISTINCT FROM g.tenant_id)")
                .param(subjectId)
                .query((row, index) -> new Grant(
                        Grant.Scope.valueOf(row.getString("scope_kind")),
                        row.getObject("tenant_id", UUID.class),
                        row.getObject("book_id", UUID.class),
                        row.getObject("operator_id", UUID.class),
                        words(row.getString("usable")),
                        words(row.getString("delegable")),
                        row.getBoolean("independent"),
                        instant(row, "expires_at"),
                        row.getBoolean("confirmed"),
                        row.getLong("attested_epoch")))
                .list();
    }

    @Override
    public List<Restriction> restrictions(UUID subjectId) {
        return db.sql("SELECT kind, tenant_id, book_id FROM restriction WHERE subject_id = ? AND lifted_at IS NULL")
                .param(subjectId)
                .query((row, index) -> new Restriction(
                        Restriction.Kind.valueOf(row.getString("kind")),
                        row.getObject("tenant_id", UUID.class),
                        row.getObject("book_id", UUID.class)))
                .list();
    }

    @Override
    public long version(UUID tenantId) {
        return db.sql("SELECT version FROM tenant_access WHERE tenant_id = ?")
                .param(tenantId == null ? PLATFORM : tenantId)
                .query(Long.class)
                .optional()
                .orElse(0L);
    }

    @Override
    public UUID actorRef(UUID tenantId, UUID subjectId) {
        db.sql("INSERT INTO actor_ref (tenant_id, subject_id, actor_ref) VALUES (?, ?, ?) ON CONFLICT DO NOTHING")
                .params(tenantId, subjectId, UUID.randomUUID())
                .update();
        return db.sql("SELECT actor_ref FROM actor_ref WHERE tenant_id = ? AND subject_id = ?")
                .params(tenantId, subjectId)
                .query(UUID.class)
                .single();
    }

    @Override
    public UUID sessionRef(UUID tenantId, UUID sessionId) {
        db.sql("INSERT INTO session_ref (tenant_id, session_id, session_ref) VALUES (?, ?, ?) "
                        + "ON CONFLICT DO NOTHING")
                .params(tenantId, sessionId, UUID.randomUUID())
                .update();
        return db.sql("SELECT session_ref FROM session_ref WHERE tenant_id = ? AND session_id = ?")
                .params(tenantId, sessionId)
                .query(UUID.class)
                .single();
    }

    @Override
    public Optional<UUID> subjectOfActor(UUID tenantId, UUID actorRef) {
        return db.sql("SELECT subject_id FROM actor_ref WHERE tenant_id = ? AND actor_ref = ?")
                .params(tenantId, actorRef)
                .query(UUID.class)
                .optional();
    }

    @Override
    public Optional<UUID> sessionOfRef(UUID tenantId, UUID sessionRef) {
        return db.sql("SELECT session_id FROM session_ref WHERE tenant_id = ? AND session_ref = ?")
                .params(tenantId, sessionRef)
                .query(UUID.class)
                .optional();
    }

    @Override
    public void record(Decision d) {
        db.sql("INSERT INTO decision (id, at, kind, presenter, target, subject_id, session_id, scope_kind, tenant_id, "
                        + "book_id, access_class, permissions, outcome, reason, grant_version, epoch, context_id, "
                        + "operation, operation_key, request_hash, correlation) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        d.id(),
                        time(d.at()),
                        d.kind(),
                        d.presenter(),
                        d.target(),
                        d.subjectId(),
                        d.sessionId(),
                        d.scopeKind(),
                        d.tenantId(),
                        d.bookId(),
                        d.accessClass(),
                        d.permissions(),
                        d.outcome(),
                        d.reason(),
                        d.grantVersion(),
                        d.epoch(),
                        d.contextId(),
                        d.operation(),
                        d.operationKey(),
                        d.requestHash(),
                        d.correlation())
                .update();
    }

    private static Permission permission(ResultSet row, int index) throws SQLException {
        return new Permission(
                row.getString("name"),
                words(row.getString("audiences")),
                words(row.getString("scope_kinds")).stream()
                        .map(ScopeKind::valueOf)
                        .collect(Collectors.toSet()),
                Permission.Risk.valueOf(row.getString("risk")),
                words(row.getString("states")),
                row.getBoolean("two_person"));
    }

    private static Set<String> words(String list) {
        return list == null ? Set.of() : Arrays.stream(list.split(",")).collect(Collectors.toSet());
    }
}

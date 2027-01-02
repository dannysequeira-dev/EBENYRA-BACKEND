package com.ebenyra.identity.adapter.out.persistence;

import static com.ebenyra.identity.adapter.out.persistence.Sql.instant;
import static com.ebenyra.identity.adapter.out.persistence.Sql.time;

import com.ebenyra.identity.application.port.Governance;
import com.ebenyra.identity.domain.Grant;
import com.ebenyra.identity.domain.GrantSpec;
import com.ebenyra.identity.domain.Restriction;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

public final class JdbcGovernance implements Governance {

    private static final UUID PLATFORM = new UUID(0, 0);

    private static final String ROLE = "SELECT r.id, v.version, r.tenant_id, r.name, r.independent, r.system, "
            + "r.grant_scopes, v.withdrawn_at, "
            + "(SELECT string_agg(p.permission, ',') FROM role_permission p WHERE p.role_id = r.id "
            + "AND p.version = v.version AND p.usable) AS usable, "
            + "(SELECT string_agg(p.permission, ',') FROM role_permission p WHERE p.role_id = r.id "
            + "AND p.version = v.version AND p.delegable) AS delegable "
            + "FROM access_role r JOIN role_version v ON v.role_id = r.id ";

    private static final String LATEST =
            "AND v.version = (SELECT max(m.version) FROM role_version m WHERE m.role_id = r.id) ";

    private static final String GRANT = "SELECT g.id, g.subject_id, g.tenant_id, g.role_id, g.scope_kind, g.book_id, "
            + "g.operator_id, g.expires_at, g.confirmed, g.attested_epoch, r.independent, "
            + "(SELECT string_agg(p.permission, ',') FROM role_permission p WHERE p.role_id = g.role_id "
            + "AND p.version = g.role_version AND p.usable) AS usable, "
            + "(SELECT string_agg(p.permission, ',') FROM role_permission p WHERE p.role_id = g.role_id "
            + "AND p.version = g.role_version AND p.delegable) AS delegable "
            + "FROM access_grant g JOIN access_role r ON r.id = g.role_id "
            + "JOIN role_version v ON v.role_id = g.role_id AND v.version = g.role_version "
            + "WHERE g.revoked_at IS NULL AND v.withdrawn_at IS NULL "
            + "AND (r.system OR r.tenant_id IS NOT DISTINCT FROM g.tenant_id) ";

    private final JdbcClient db;
    private final JsonMapper json;

    public JdbcGovernance(JdbcClient db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    private static UUID head(UUID tenantId) {
        return tenantId == null ? PLATFORM : tenantId;
    }

    @Override
    public void lockTenant(UUID tenantId) {
        db.sql("INSERT INTO tenant_access (tenant_id, version) VALUES (?, 1) ON CONFLICT DO NOTHING")
                .param(head(tenantId))
                .update();
        db.sql("SELECT version FROM tenant_access WHERE tenant_id = ? FOR UPDATE")
                .param(head(tenantId))
                .query(Long.class)
                .single();
    }

    @Override
    public void raiseVersion(UUID tenantId) {
        db.sql("UPDATE tenant_access SET version = version + 1 WHERE tenant_id = ?")
                .param(head(tenantId))
                .update();
    }

    @Override
    public boolean marked(UUID tenantId) {
        return db.sql("SELECT count(*) FROM tenant_access WHERE tenant_id = ? AND marked_at IS NOT NULL")
                        .param(head(tenantId))
                        .query(Integer.class)
                        .single()
                > 0;
    }

    @Override
    public void mark(UUID tenantId, Instant now) {
        db.sql("UPDATE tenant_access SET marked_at = ? WHERE tenant_id = ? AND marked_at IS NULL")
                .params(time(now), head(tenantId))
                .update();
    }

    @Override
    public List<UUID> tenantsOf(UUID subjectId) {
        return db.sql("SELECT tenant_id FROM access_grant WHERE subject_id = ? AND revoked_at IS NULL "
                        + "AND tenant_id IS NOT NULL UNION "
                        + "SELECT tenant_id FROM restriction WHERE subject_id = ? AND lifted_at IS NULL ORDER BY 1")
                .params(subjectId, subjectId)
                .query(UUID.class)
                .list();
    }

    @Override
    public List<UUID> holders(UUID tenantId) {
        return tenantId == null
                ? db.sql("SELECT DISTINCT subject_id FROM access_grant WHERE tenant_id IS NULL AND revoked_at IS NULL")
                        .query(UUID.class)
                        .list()
                : db.sql("SELECT DISTINCT subject_id FROM access_grant WHERE tenant_id = ? AND revoked_at IS NULL")
                        .param(tenantId)
                        .query(UUID.class)
                        .list();
    }

    @Override
    public Optional<Role> role(UUID roleId) {
        return db.sql(ROLE + LATEST + "WHERE r.id = ?")
                .param(roleId)
                .query(JdbcGovernance::role)
                .optional();
    }

    @Override
    public Optional<Role> roleOfGrant(UUID grantId) {
        return db.sql(ROLE + "JOIN access_grant g ON g.role_id = v.role_id AND g.role_version = v.version "
                        + "WHERE g.id = ?")
                .param(grantId)
                .query(JdbcGovernance::role)
                .optional();
    }

    @Override
    public List<Role> roles(UUID tenantId) {
        return db.sql(ROLE + LATEST + "WHERE r.system OR r.tenant_id = ? ORDER BY r.name, r.id")
                .param(head(tenantId))
                .query(JdbcGovernance::role)
                .list();
    }

    @Override
    public void saveRole(Role role, Instant now) {
        if (role.version() == 1) {
            db.sql("INSERT INTO access_role (id, tenant_id, name, independent) VALUES (?, ?, ?, ?)")
                    .params(role.id(), role.tenantId(), role.name(), role.independent())
                    .update();
        }
        db.sql("INSERT INTO role_version (role_id, version, created_at) VALUES (?, ?, ?)")
                .params(role.id(), role.version(), time(now))
                .update();
        Set<String> all = new HashSet<>(role.usable());
        all.addAll(role.delegable());
        for (String permission : all) {
            db.sql("INSERT INTO role_permission (role_id, version, permission, usable, delegable) "
                            + "VALUES (?, ?, ?, ?, ?)")
                    .params(
                            role.id(),
                            role.version(),
                            permission,
                            role.usable().contains(permission),
                            role.delegable().contains(permission))
                    .update();
        }
        db.sql("UPDATE role_version SET published_at = ? WHERE role_id = ? AND version = ?")
                .params(time(now), role.id(), role.version())
                .update();
    }

    @Override
    public void withdraw(UUID roleId, Instant now) {
        db.sql("UPDATE role_version SET withdrawn_at = ? WHERE role_id = ? AND withdrawn_at IS NULL")
                .params(time(now), roleId)
                .update();
    }

    @Override
    public List<Held> grantsOf(UUID tenantId) {
        return tenantId == null
                ? db.sql(GRANT + "AND g.tenant_id IS NULL ORDER BY g.created_at, g.id")
                        .query(JdbcGovernance::held)
                        .list()
                : db.sql(GRANT + "AND g.tenant_id = ? ORDER BY g.created_at, g.id")
                        .param(tenantId)
                        .query(JdbcGovernance::held)
                        .list();
    }

    @Override
    public Optional<Held> grant(UUID grantId) {
        return db.sql(GRANT + "AND g.id = ?")
                .param(grantId)
                .query(JdbcGovernance::held)
                .optional();
    }

    @Override
    public List<Held> grantsOfSubject(UUID subjectId) {
        return db.sql(GRANT + "AND g.subject_id = ? ORDER BY g.created_at, g.id")
                .param(subjectId)
                .query(JdbcGovernance::held)
                .list();
    }

    @Override
    public void giveGrant(
            UUID subjectId,
            UUID tenantId,
            GrantSpec spec,
            int roleVersion,
            long epoch,
            UUID requestedBy,
            UUID approvedBy,
            Instant now) {
        db.sql("INSERT INTO access_grant (id, subject_id, tenant_id, role_id, role_version, scope_kind, book_id, "
                        + "operator_id, created_at, expires_at, confirmed, attested_epoch, requested_by, approved_by) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, true, ?, ?, ?)")
                .params(
                        UUID.randomUUID(),
                        subjectId,
                        tenantId,
                        spec.roleId(),
                        roleVersion,
                        spec.scope().name(),
                        spec.bookId(),
                        spec.operatorId(),
                        time(now),
                        time(spec.expiresAt()),
                        epoch,
                        requestedBy,
                        approvedBy)
                .update();
    }

    @Override
    public void revoke(UUID grantId, Instant now) {
        db.sql("UPDATE access_grant SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL")
                .params(time(now), grantId)
                .update();
    }

    @Override
    public void unconfirm(UUID subjectId) {
        db.sql("UPDATE access_grant SET confirmed = false WHERE subject_id = ? AND revoked_at IS NULL")
                .param(subjectId)
                .update();
    }

    @Override
    public void confirm(UUID grantId, long epoch) {
        db.sql("UPDATE access_grant SET confirmed = true, attested_epoch = ? WHERE id = ? AND revoked_at IS NULL")
                .params(epoch, grantId)
                .update();
    }

    @Override
    public List<Restricted> restrictionsOf(UUID subjectId) {
        return db.sql("SELECT id, subject_id, tenant_id, kind, book_id, lifted_at FROM restriction "
                        + "WHERE subject_id = ? AND lifted_at IS NULL")
                .param(subjectId)
                .query(JdbcGovernance::restricted)
                .list();
    }

    @Override
    public Optional<Restricted> restriction(UUID restrictionId) {
        return db.sql("SELECT id, subject_id, tenant_id, kind, book_id, lifted_at FROM restriction WHERE id = ?")
                .param(restrictionId)
                .query(JdbcGovernance::restricted)
                .optional();
    }

    @Override
    public void restrict(Restricted restriction, UUID placedBy, Instant now) {
        db.sql("INSERT INTO restriction (id, subject_id, tenant_id, kind, book_id, created_at, placed_by) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)")
                .params(
                        restriction.id(),
                        restriction.subjectId(),
                        restriction.tenantId(),
                        restriction.kind().name(),
                        restriction.bookId(),
                        time(now),
                        placedBy)
                .update();
    }

    @Override
    public void lift(UUID restrictionId, Instant now) {
        db.sql("UPDATE restriction SET lifted_at = ? WHERE id = ? AND lifted_at IS NULL")
                .params(time(now), restrictionId)
                .update();
    }

    @Override
    public Set<UUID> restrictedBy(UUID actorId, Instant since) {
        return new HashSet<>(db.sql("SELECT subject_id FROM restriction WHERE placed_by = ? AND created_at > ?")
                .params(actorId, time(since))
                .query(UUID.class)
                .list());
    }

    @Override
    public Set<UUID> containedBy(UUID actorId, String action, Instant since) {
        return new HashSet<>(
                db.sql("SELECT subject_id FROM staff_containment WHERE actor_id = ? AND action = ? AND at > ?")
                        .params(actorId, action, time(since))
                        .query(UUID.class)
                        .list());
    }

    @Override
    public void contained(UUID actorId, UUID subjectId, String action, Instant now) {
        db.sql("INSERT INTO staff_containment (id, actor_id, subject_id, action, at) VALUES (?, ?, ?, ?, ?)")
                .params(UUID.randomUUID(), actorId, subjectId, action, time(now))
                .update();
    }

    @Override
    public void create(Change change) {
        db.sql("INSERT INTO access_change (id, kind, tenant_id, requester, payload, state, created_at, expires_at, "
                        + "epoch) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        change.id(),
                        change.kind(),
                        change.tenantId(),
                        change.requester(),
                        json.writeValueAsString(new TreeMap<>(change.payload())),
                        change.state(),
                        time(change.createdAt()),
                        time(change.expiresAt()),
                        change.epoch())
                .update();
    }

    @Override
    public Optional<Change> lockChange(UUID changeId) {
        return db.sql("SELECT * FROM access_change WHERE id = ? FOR UPDATE")
                .param(changeId)
                .query(this::change)
                .optional();
    }

    @Override
    public void decide(UUID changeId, String state, UUID decidedBy, Instant now) {
        db.sql("UPDATE access_change SET state = ?, decided_by = ?, decided_at = ? WHERE id = ?")
                .params(state, decidedBy, time(now), changeId)
                .update();
    }

    @Override
    public List<Change> pending(UUID tenantId) {
        return tenantId == null
                ? db.sql("SELECT * FROM access_change WHERE tenant_id IS NULL AND state = 'PENDING' "
                                + "ORDER BY created_at, id")
                        .query(this::change)
                        .list()
                : db.sql("SELECT * FROM access_change WHERE tenant_id = ? AND state = 'PENDING' "
                                + "ORDER BY created_at, id")
                        .param(tenantId)
                        .query(this::change)
                        .list();
    }

    @Override
    public Set<UUID> peopleOfApplied(String kind, UUID subjectId) {
        Set<UUID> people = new HashSet<>();
        db.sql("SELECT requester, decided_by FROM access_change WHERE kind = ? AND state = 'APPLIED' "
                        + "AND payload LIKE ?")
                .params(kind, "%\"subject\":\"" + subjectId + "\"%")
                .query((row, index) ->
                        List.of(row.getObject("requester", UUID.class), row.getObject("decided_by", UUID.class)))
                .list()
                .forEach(people::addAll);
        return people;
    }

    @Override
    public Optional<RecoveryKey> recoveryKey(UUID tenantId) {
        return db.sql("SELECT * FROM tenant_recovery_key WHERE tenant_id = ? ORDER BY version DESC LIMIT 1")
                .param(tenantId)
                .query(JdbcGovernance::key)
                .optional();
    }

    @Override
    public void storeKey(RecoveryKey key, UUID registeredBy, UUID approvedBy, Instant now) {
        db.sql("INSERT INTO tenant_recovery_key (tenant_id, version, public_key, fingerprint, holder_one, "
                        + "holder_two, registered_by, approved_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        key.tenantId(),
                        key.version(),
                        key.publicKey(),
                        key.fingerprint(),
                        key.holderOne(),
                        key.holderTwo(),
                        registeredBy,
                        approvedBy,
                        time(now))
                .update();
    }

    @Override
    public Optional<WitnessedKey> witnessedKey(UUID tenantId) {
        return db.sql("SELECT version, fingerprint FROM recovery_key_witness WHERE tenant_id = ?")
                .param(tenantId)
                .query((row, index) -> new WitnessedKey(row.getInt("version"), row.getString("fingerprint")))
                .optional();
    }

    @Override
    public void witnessKey(UUID tenantId, int version, String fingerprint) {
        db.sql("INSERT INTO recovery_key_witness AS held (tenant_id, version, fingerprint) VALUES (?, ?, ?) "
                        + "ON CONFLICT (tenant_id) DO UPDATE SET version = excluded.version, "
                        + "fingerprint = excluded.fingerprint WHERE held.version < excluded.version")
                .params(tenantId, version, fingerprint)
                .update();
    }

    @Override
    public int containmentsSince(Instant since) {
        return db.sql("SELECT count(*) FROM staff_containment WHERE at > ?")
                .param(time(since))
                .query(Integer.class)
                .single();
    }

    @Override
    public int tenantStatementsSince(Instant since) {
        return db.sql("SELECT count(*) FROM tenant_statement_use WHERE used_at > ?")
                .param(time(since))
                .query(Integer.class)
                .single();
    }

    @Override
    public boolean useStatement(UUID statementId, UUID tenantId, String purpose, Instant now) {
        return db.sql("INSERT INTO tenant_statement_use (statement_id, tenant_id, purpose, used_at) "
                                + "VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING")
                        .params(statementId, tenantId, purpose, time(now))
                        .update()
                == 1;
    }

    @Override
    public List<RecoveryKey> recoveryKeys() {
        return db.sql("SELECT DISTINCT ON (tenant_id) * FROM tenant_recovery_key ORDER BY tenant_id, version DESC")
                .query(JdbcGovernance::key)
                .list();
    }

    @Override
    public List<Marked> marks() {
        return db.sql("SELECT tenant_id, marked_at FROM tenant_access WHERE marked_at IS NOT NULL ORDER BY tenant_id")
                .query((row, index) -> new Marked(row.getObject("tenant_id", UUID.class), instant(row, "marked_at")))
                .list();
    }

    private Change change(ResultSet row, int index) throws SQLException {
        Map<String, String> payload =
                json.readValue(row.getString("payload"), new TypeReference<Map<String, String>>() {});
        return new Change(
                row.getObject("id", UUID.class),
                row.getString("kind"),
                row.getObject("tenant_id", UUID.class),
                row.getObject("requester", UUID.class),
                payload,
                row.getString("state"),
                instant(row, "created_at"),
                instant(row, "expires_at"),
                row.getLong("epoch"));
    }

    private static RecoveryKey key(ResultSet row, int index) throws SQLException {
        return new RecoveryKey(
                row.getObject("tenant_id", UUID.class),
                row.getInt("version"),
                row.getString("public_key"),
                row.getString("fingerprint"),
                row.getString("holder_one"),
                row.getString("holder_two"));
    }

    private static Restricted restricted(ResultSet row, int index) throws SQLException {
        return new Restricted(
                row.getObject("id", UUID.class),
                row.getObject("subject_id", UUID.class),
                row.getObject("tenant_id", UUID.class),
                Restriction.Kind.valueOf(row.getString("kind")),
                row.getObject("book_id", UUID.class),
                row.getObject("lifted_at") != null);
    }

    private static Role role(ResultSet row, int index) throws SQLException {
        return new Role(
                row.getObject("id", UUID.class),
                row.getInt("version"),
                row.getObject("tenant_id", UUID.class),
                row.getString("name"),
                row.getBoolean("independent"),
                row.getBoolean("system"),
                words(row.getString("grant_scopes")).stream()
                        .map(Grant.Scope::valueOf)
                        .collect(Collectors.toSet()),
                words(row.getString("usable")),
                words(row.getString("delegable")),
                row.getObject("withdrawn_at") != null);
    }

    private static Held held(ResultSet row, int index) throws SQLException {
        UUID tenant = row.getObject("tenant_id", UUID.class);
        Grant grant = new Grant(
                Grant.Scope.valueOf(row.getString("scope_kind")),
                tenant,
                row.getObject("book_id", UUID.class),
                row.getObject("operator_id", UUID.class),
                words(row.getString("usable")),
                words(row.getString("delegable")),
                row.getBoolean("independent"),
                instant(row, "expires_at"),
                row.getBoolean("confirmed"),
                row.getLong("attested_epoch"));
        return new Held(
                row.getObject("id", UUID.class),
                row.getObject("subject_id", UUID.class),
                tenant,
                row.getObject("role_id", UUID.class),
                grant);
    }

    private static Set<String> words(String list) {
        return list == null ? Set.of() : Arrays.stream(list.split(",")).collect(Collectors.toSet());
    }
}

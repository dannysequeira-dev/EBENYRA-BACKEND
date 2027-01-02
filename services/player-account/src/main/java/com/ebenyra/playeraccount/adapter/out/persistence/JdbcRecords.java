package com.ebenyra.playeraccount.adapter.out.persistence;

import com.ebenyra.playeraccount.application.port.Records;
import com.ebenyra.playeraccount.domain.Account;
import com.ebenyra.playeraccount.domain.Restriction;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** What is not an aggregate goes through explicit SQL on the connection of the transaction (ADR-027). */
@Repository
public class JdbcRecords implements Records {

    private static final TypeReference<Map<String, String>> TEXTS = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcRecords(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void guard(UUID tenantId, UUID realmId, UUID subjectId) {
        jdbc.sql("INSERT INTO subject_guard (tenant_id, realm_id, subject_id) VALUES (?, ?, ?) "
                        + "ON CONFLICT DO NOTHING")
                .params(tenantId, realmId, subjectId)
                .update();
        jdbc.sql("SELECT 1 FROM subject_guard WHERE tenant_id = ? AND realm_id = ? AND subject_id = ? FOR UPDATE")
                .params(tenantId, realmId, subjectId)
                .query(Integer.class)
                .single();
    }

    @Override
    public Optional<Long> nextNumber(UUID tenantId, UUID bookId, long epoch, long start, long block) {
        jdbc.sql("INSERT INTO book_number (tenant_id, book_id, epoch, start_at, next_n) VALUES (?, ?, ?, ?, 0) "
                        + "ON CONFLICT DO NOTHING")
                .params(tenantId, bookId, epoch, start)
                .update();
        return jdbc.sql("UPDATE book_number SET next_n = next_n + 1 WHERE tenant_id = :tenant AND book_id = :book "
                        + "AND epoch = :epoch AND next_n < :block "
                        + "RETURNING start_at + (epoch - 1) * :block + next_n - 1")
                .param("tenant", tenantId)
                .param("book", bookId)
                .param("epoch", epoch)
                .param("block", block)
                .query(Long.class)
                .optional();
    }

    @Override
    public void status(Account account, String cause, String actor, Instant at) {
        jdbc.sql("INSERT INTO status_change (account_id, version, tenant_id, book_id, state, cause, actor, at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        account.id(),
                        account.version(),
                        account.tenantId(),
                        account.bookId(),
                        account.state().name(),
                        cause,
                        actor,
                        Sql.at(at))
                .update();
    }

    @Override
    public List<Map<String, Object>> history(UUID tenantId, UUID accountId) {
        return jdbc.sql("SELECT version, state, cause, at FROM status_change "
                        + "WHERE tenant_id = ? AND account_id = ? ORDER BY version DESC LIMIT 100")
                .params(tenantId, accountId)
                .query((row, n) -> {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("version", row.getLong("version"));
                    entry.put("state", row.getString("state"));
                    entry.put("cause", row.getString("cause"));
                    entry.put("at", Sql.instant(row, "at").toString());
                    return entry;
                })
                .list();
    }

    @Override
    public void acceptTerms(Account account, String version, Instant at) {
        jdbc.sql("INSERT INTO terms_acceptance (account_id, terms_version, tenant_id, book_id, at) "
                        + "VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING")
                .params(account.id(), version, account.tenantId(), account.bookId(), Sql.at(at))
                .update();
    }

    @Override
    public void restrict(Restriction restriction) {
        jdbc.sql("INSERT INTO account_restriction (id, tenant_id, book_id, account_id, kind, class, operations, "
                        + "reason_code, placed_by, placed_at, case_id) "
                        + "VALUES (:id, :tenant, :book, :account, :kind, :class, :operations, :reason, :actor, :at, "
                        + ":case)")
                .param("id", restriction.id())
                .param("tenant", restriction.tenantId())
                .param("book", restriction.bookId())
                .param("account", restriction.accountId())
                .param("kind", restriction.kind().name())
                .param("class", restriction.level().name())
                .param("operations", String.join(",", new TreeSet<>(restriction.operations())))
                .param("reason", restriction.reasonCode())
                .param("actor", restriction.placedBy())
                .param("at", Sql.at(restriction.placedAt()))
                .param("case", restriction.caseId(), Types.OTHER)
                .update();
    }

    @Override
    public List<Restriction> restrictions(UUID tenantId, UUID accountId) {
        return jdbc.sql("SELECT * FROM account_restriction WHERE tenant_id = ? AND account_id = ? "
                        + "ORDER BY placed_at, id")
                .params(tenantId, accountId)
                .query((row, n) -> restriction(row))
                .list();
    }

    private static Restriction restriction(ResultSet row) throws SQLException {
        return new Restriction(
                Sql.uuid(row, "id"),
                Sql.uuid(row, "tenant_id"),
                Sql.uuid(row, "book_id"),
                Sql.uuid(row, "account_id"),
                Restriction.Kind.valueOf(row.getString("kind")),
                Restriction.Level.valueOf(row.getString("class")),
                Set.of(row.getString("operations").split(",")),
                row.getString("reason_code"),
                row.getString("placed_by"),
                Sql.instant(row, "placed_at"),
                Sql.uuid(row, "case_id"),
                Sql.instant(row, "lifted_at"));
    }

    @Override
    public void lift(UUID tenantId, UUID restrictionId, String requester, String approver, Instant at) {
        jdbc.sql("UPDATE account_restriction SET lifted_at = ?, lift_requester = ?, lift_approver = ? "
                        + "WHERE tenant_id = ? AND id = ?")
                .params(Sql.at(at), requester, approver, tenantId, restrictionId)
                .update();
    }

    @Override
    public boolean protectedIdentity(UUID tenantId, UUID realmId, UUID subjectId) {
        return protectionAsked(tenantId, realmId, subjectId)
                || jdbc.sql("SELECT EXISTS (SELECT 1 FROM account_restriction r JOIN player_account a "
                                + "ON a.tenant_id = r.tenant_id AND a.id = r.account_id "
                                + "WHERE a.tenant_id = ? AND a.realm_id = ? AND a.subject_id = ? "
                                + "AND r.class = 'PROTECTIVE' AND r.lifted_at IS NULL)")
                        .params(tenantId, realmId, subjectId)
                        .query(Boolean.class)
                        .single();
    }

    @Override
    public boolean protectionAsked(UUID tenantId, UUID realmId, UUID subjectId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM protective_case WHERE tenant_id = :tenant "
                        + "AND realm_id = :realm AND subject_id = :subject) OR EXISTS (SELECT 1 FROM protective_request "
                        + "WHERE tenant_id = :tenant AND realm_id = :realm AND subject_id = :subject)")
                .param("tenant", tenantId)
                .param("realm", realmId)
                .param("subject", subjectId)
                .query(Boolean.class)
                .single();
    }

    @Override
    public void closureRequested(Account account, String reasonCode, Instant at) {
        jdbc.sql("INSERT INTO closure_request (account_id, tenant_id, book_id, reason_code, requested_at) "
                        + "VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING")
                .params(account.id(), account.tenantId(), account.bookId(), reasonCode, Sql.at(at))
                .update();
    }

    @Override
    public boolean closureAsked(UUID tenantId, UUID accountId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM closure_request WHERE tenant_id = ? AND account_id = ?)")
                .params(tenantId, accountId)
                .query(Boolean.class)
                .single();
    }

    @Override
    public void protectiveRequest(UUID id, Account account, Instant at) {
        jdbc.sql("INSERT INTO protective_request (id, tenant_id, realm_id, subject_id, book_id, account_id, "
                        + "requested_at) VALUES (?, ?, ?, ?, ?, ?, ?)")
                .params(
                        id,
                        account.tenantId(),
                        account.realmId(),
                        account.subjectId(),
                        account.bookId(),
                        account.id(),
                        Sql.at(at))
                .update();
    }

    @Override
    public List<Request> openRequests(UUID tenantId) {
        return jdbc.sql("SELECT id, book_id, account_id, requested_at FROM protective_request "
                        + "WHERE tenant_id = ? AND case_id IS NULL ORDER BY requested_at, id LIMIT 100")
                .params(tenantId)
                .query((row, n) -> new Request(
                        Sql.uuid(row, "id"),
                        Sql.uuid(row, "book_id"),
                        Sql.uuid(row, "account_id"),
                        Sql.instant(row, "requested_at")))
                .list();
    }

    @Override
    public long openRequestCount() {
        return jdbc.sql("SELECT count(*) FROM protective_request WHERE case_id IS NULL")
                .query(Long.class)
                .single();
    }

    @Override
    public void openCase(Case opened, String officer) {
        jdbc.sql("INSERT INTO protective_case (id, tenant_id, realm_id, subject_id, reason_code, opened_by, "
                        + "opened_at) VALUES (?, ?, ?, ?, ?, ?, ?)")
                .params(
                        opened.id(),
                        opened.tenantId(),
                        opened.realmId(),
                        opened.subjectId(),
                        opened.reasonCode(),
                        officer,
                        Sql.at(opened.openedAt()))
                .update();
    }

    @Override
    public void attach(UUID tenantId, UUID realmId, UUID subjectId, UUID caseId) {
        jdbc.sql("UPDATE protective_request SET case_id = ? WHERE tenant_id = ? AND realm_id = ? "
                        + "AND subject_id = ? AND case_id IS NULL")
                .params(caseId, tenantId, realmId, subjectId)
                .update();
    }

    @Override
    public Optional<Case> protectiveCase(UUID tenantId, UUID caseId) {
        return jdbc.sql("SELECT * FROM protective_case WHERE tenant_id = ? AND id = ?")
                .params(tenantId, caseId)
                .query((row, n) -> openedCase(row))
                .optional();
    }

    @Override
    public List<Case> casesOf(UUID tenantId, UUID realmId, UUID subjectId) {
        return jdbc.sql("SELECT * FROM protective_case WHERE tenant_id = ? AND realm_id = ? AND subject_id = ? "
                        + "ORDER BY opened_at, id")
                .params(tenantId, realmId, subjectId)
                .query((row, n) -> openedCase(row))
                .list();
    }

    private static Case openedCase(ResultSet row) throws SQLException {
        return new Case(
                Sql.uuid(row, "id"),
                Sql.uuid(row, "tenant_id"),
                Sql.uuid(row, "realm_id"),
                Sql.uuid(row, "subject_id"),
                row.getString("reason_code"),
                Sql.instant(row, "opened_at"));
    }

    @Override
    public void caseAccount(UUID caseId, Account account, String state, String failure, Instant at) {
        jdbc.sql("INSERT INTO case_account (case_id, account_id, tenant_id, book_id, state, failure, updated_at) "
                        + "VALUES (:case, :account, :tenant, :book, :state, :failure, :at) "
                        + "ON CONFLICT (case_id, account_id) DO UPDATE SET state = EXCLUDED.state, "
                        + "failure = EXCLUDED.failure, updated_at = EXCLUDED.updated_at")
                .param("case", caseId)
                .param("account", account.id())
                .param("tenant", account.tenantId())
                .param("book", account.bookId())
                .param("state", state)
                .param("failure", failure, Types.VARCHAR)
                .param("at", Sql.at(at))
                .update();
    }

    @Override
    public List<CaseAccount> caseAccounts(UUID tenantId, UUID caseId) {
        return jdbc.sql("SELECT account_id, book_id, state, failure FROM case_account "
                        + "WHERE tenant_id = ? AND case_id = ? ORDER BY account_id")
                .params(tenantId, caseId)
                .query((row, n) -> new CaseAccount(
                        Sql.uuid(row, "account_id"),
                        Sql.uuid(row, "book_id"),
                        row.getString("state"),
                        row.getString("failure")))
                .list();
    }

    /** The table of a field is the part of its name before the dot. */
    private static String table(String name) {
        return switch (name.substring(0, name.indexOf('.'))) {
            case "profile" -> "profile";
            case "contact" -> "contact_reference";
            case "external" -> "external_reference";
            default -> throw new IllegalArgumentException("Unknown field " + name);
        };
    }

    @Override
    public void seal(Account account, Sealed value, Instant at) {
        String table = table(value.name());
        jdbc.sql("INSERT INTO " + table + " (account_id, name, tenant_id, book_id, key_version, sealed, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (account_id, name) DO UPDATE SET "
                        + "key_version = EXCLUDED.key_version, sealed = EXCLUDED.sealed, "
                        + "updated_at = EXCLUDED.updated_at")
                .params(
                        account.id(),
                        value.name(),
                        account.tenantId(),
                        account.bookId(),
                        value.keyVersion(),
                        value.bytes(),
                        Sql.at(at))
                .update();
    }

    @Override
    public List<Sealed> sealed(UUID tenantId, UUID accountId) {
        return jdbc.sql("SELECT name, key_version, sealed FROM profile WHERE tenant_id = :tenant "
                        + "AND account_id = :account UNION ALL "
                        + "SELECT name, key_version, sealed FROM contact_reference WHERE tenant_id = :tenant "
                        + "AND account_id = :account UNION ALL "
                        + "SELECT name, key_version, sealed FROM external_reference WHERE tenant_id = :tenant "
                        + "AND account_id = :account ORDER BY name")
                .param("tenant", tenantId)
                .param("account", accountId)
                .query((row, n) -> new Sealed(row.getString("name"), row.getInt("key_version"), row.getBytes("sealed")))
                .list();
    }

    @Override
    public long reveals(UUID tenantId, String actor, Instant since) {
        // Two reveals of one person never count past each other: the lock ends with the transaction.
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")
                .params("reveal:" + tenantId + ":" + actor)
                .query((row, n) -> 0)
                .single();
        return jdbc.sql("SELECT count(*) FROM private_read WHERE tenant_id = ? AND actor = ? AND at > ?")
                .params(tenantId, actor, Sql.at(since))
                .query(Long.class)
                .single();
    }

    @Override
    public void revealed(Account account, String field, String actor, String reason, Instant at) {
        jdbc.sql("INSERT INTO private_read (id, tenant_id, book_id, account_id, field, actor, reason, at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        UUID.randomUUID(),
                        account.tenantId(),
                        account.bookId(),
                        account.id(),
                        field,
                        actor,
                        reason,
                        Sql.at(at))
                .update();
    }

    @Override
    public Optional<String> agent(UUID tenantId, UUID accountId) {
        return jdbc.sql("SELECT agent_ref FROM agent_assignment WHERE tenant_id = ? AND account_id = ? "
                        + "AND valid_to IS NULL")
                .params(tenantId, accountId)
                .query(String.class)
                .optional();
    }

    @Override
    public void assignAgent(Account account, String agentRef, Instant at) {
        jdbc.sql("UPDATE agent_assignment SET valid_to = ? WHERE tenant_id = ? AND account_id = ? "
                        + "AND valid_to IS NULL")
                .params(Sql.at(at), account.tenantId(), account.id())
                .update();
        jdbc.sql("INSERT INTO agent_assignment (id, tenant_id, book_id, account_id, agent_ref, valid_from) "
                        + "VALUES (?, ?, ?, ?, ?, ?)")
                .params(UUID.randomUUID(), account.tenantId(), account.bookId(), account.id(), agentRef, Sql.at(at))
                .update();
    }

    @Override
    public void request(Change change, Instant now) {
        jdbc.sql("INSERT INTO change_request (id, tenant_id, book_id, action, account_id, content, digest, requester, "
                        + "state, epoch, created_at, expires_at) "
                        + "VALUES (:id, :tenant, :book, :action, :account, :content, :digest, :requester, 'PENDING', "
                        + ":epoch, :now, :expires)")
                .param("id", change.id())
                .param("tenant", change.tenantId())
                .param("book", change.bookId())
                .param("action", change.action())
                .param("account", change.accountId(), Types.OTHER)
                .param("content", json.writeValueAsString(change.content()))
                .param("digest", change.digest())
                .param("requester", change.requester())
                .param("epoch", change.epoch())
                .param("now", Sql.at(now))
                .param("expires", Sql.at(change.expiresAt()))
                .update();
    }

    @Override
    public Optional<Change> change(UUID tenantId, UUID changeId) {
        return change(tenantId, changeId, "");
    }

    @Override
    public Optional<Change> lockChange(UUID tenantId, UUID changeId) {
        return change(tenantId, changeId, " FOR NO KEY UPDATE");
    }

    private Optional<Change> change(UUID tenantId, UUID changeId, String lock) {
        return jdbc.sql("SELECT * FROM change_request WHERE tenant_id = ? AND id = ?" + lock)
                .params(tenantId, changeId)
                .query((row, n) -> new Change(
                        Sql.uuid(row, "id"),
                        Sql.uuid(row, "tenant_id"),
                        Sql.uuid(row, "book_id"),
                        row.getString("action"),
                        Sql.uuid(row, "account_id"),
                        json.readValue(row.getString("content"), TEXTS),
                        row.getString("digest"),
                        row.getString("requester"),
                        row.getString("state"),
                        row.getLong("epoch"),
                        Sql.instant(row, "expires_at")))
                .optional();
    }

    @Override
    public void decide(
            Change change, boolean approved, String approver, String reason, UUID requesterDecision, Instant at) {
        jdbc.sql("INSERT INTO change_decision (change_id, tenant_id, approver, approved, reason, "
                        + "requester_decision_id, at) VALUES (:change, :tenant, :approver, :approved, :reason, "
                        + ":decision, :at)")
                .param("change", change.id())
                .param("tenant", change.tenantId())
                .param("approver", approver)
                .param("approved", approved)
                .param("reason", reason)
                .param("decision", requesterDecision, Types.OTHER)
                .param("at", Sql.at(at))
                .update();
        jdbc.sql("UPDATE change_request SET state = ? WHERE tenant_id = ? AND id = ?")
                .params(approved ? "APPROVED" : "REJECTED", change.tenantId(), change.id())
                .update();
    }

    @Override
    public void release(UUID tenantId, UUID bookId, long epoch, String requester, String approver, Instant at) {
        jdbc.sql("INSERT INTO recovery_release (tenant_id, book_id, epoch, requester, approver, at) "
                        + "VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING")
                .params(tenantId, bookId, epoch, requester, approver, Sql.at(at))
                .update();
    }

    @Override
    public boolean released(UUID tenantId, UUID bookId, long epoch) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM recovery_release WHERE tenant_id = ? AND book_id = ? "
                        + "AND epoch = ?)")
                .params(tenantId, bookId, epoch)
                .query(Boolean.class)
                .single();
    }
}

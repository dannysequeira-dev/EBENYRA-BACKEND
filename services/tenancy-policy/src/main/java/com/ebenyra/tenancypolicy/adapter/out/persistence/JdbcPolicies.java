package com.ebenyra.tenancypolicy.adapter.out.persistence;

import com.ebenyra.tenancypolicy.application.port.Policies;
import com.ebenyra.tenancypolicy.domain.BundleRef;
import com.ebenyra.tenancypolicy.domain.Level;
import com.ebenyra.tenancypolicy.domain.PolicyKey;
import com.ebenyra.tenancypolicy.domain.Statement;
import java.sql.Types;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Policy history by SQL: versions and publications are inserted and never rewritten. */
@Repository
public class JdbcPolicies implements Policies {

    private final JdbcClient jdbc;

    public JdbcPolicies(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void lockBundle(BundleRef bundle, Owner owner, boolean exclusive) {
        jdbc.sql("""
                        INSERT INTO policy_bundle (bundle_key, level, tenant_id, operator_id, book_id, brand_id)
                        VALUES (:key, :level, :tenant, :operator, :book, :brand)
                        ON CONFLICT (bundle_key) DO NOTHING""")
                .param("key", bundle.key())
                .param("level", bundle.level().name())
                .param("tenant", owner.tenantId(), Types.OTHER)
                .param("operator", owner.operatorId(), Types.OTHER)
                .param("book", owner.bookId(), Types.OTHER)
                .param("brand", owner.brandId(), Types.OTHER)
                .update();
        jdbc.sql("SELECT 1 FROM policy_bundle WHERE bundle_key = :key"
                        + (exclusive ? " FOR NO KEY UPDATE" : " FOR SHARE"))
                .param("key", bundle.key())
                .query(Integer.class)
                .single();
    }

    @Override
    public Optional<Owner> owner(String bundleKey) {
        return jdbc.sql("""
                        SELECT tenant_id, operator_id, book_id, brand_id FROM policy_bundle
                        WHERE bundle_key = :key""")
                .param("key", bundleKey)
                .query((row, n) -> new Owner(
                        Sql.uuid(row, "tenant_id"),
                        Sql.uuid(row, "operator_id"),
                        Sql.uuid(row, "book_id"),
                        Sql.uuid(row, "brand_id")))
                .optional();
    }

    @Override
    public int nextNumber(String bundleKey) {
        return jdbc.sql("SELECT coalesce(max(number), 0) + 1 FROM policy_version WHERE bundle_key = :key")
                .param("key", bundleKey)
                .query(Integer.class)
                .single();
    }

    @Override
    public void add(
            String bundleKey,
            UUID tenantId,
            int number,
            Map<String, String> values,
            String digest,
            String author,
            String reason) {
        jdbc.sql("""
                        INSERT INTO policy_version (bundle_key, number, tenant_id, state, digest, author, reason)
                        VALUES (:key, :number, :tenant, 'DRAFT', :digest, :author, :reason)""")
                .param("key", bundleKey)
                .param("number", number)
                .param("tenant", tenantId, Types.OTHER)
                .param("digest", digest)
                .param("author", author)
                .param("reason", reason)
                .update();
        values.forEach((key, value) -> jdbc.sql("""
                        INSERT INTO policy_value (bundle_key, number, tenant_id, key, value)
                        VALUES (:bundle, :number, :tenant, :key, :value)""")
                .param("bundle", bundleKey)
                .param("number", number)
                .param("tenant", tenantId, Types.OTHER)
                .param("key", key)
                .param("value", value)
                .update());
    }

    @Override
    public Optional<Version> version(String bundleKey, int number) {
        Map<String, String> values = new LinkedHashMap<>();
        jdbc.sql("SELECT key, value FROM policy_value WHERE bundle_key = :bundle AND number = :number ORDER BY key")
                .param("bundle", bundleKey)
                .param("number", number)
                .query(row -> {
                    values.put(row.getString("key"), row.getString("value"));
                });
        return jdbc.sql("""
                        SELECT state, digest, author FROM policy_version
                        WHERE bundle_key = :bundle AND number = :number""")
                .param("bundle", bundleKey)
                .param("number", number)
                .query((row, n) ->
                        new Version(row.getString("state"), row.getString("digest"), row.getString("author"), values))
                .optional();
    }

    @Override
    public void submit(String bundleKey, int number) {
        jdbc.sql("""
                        UPDATE policy_version SET state = 'SUBMITTED', submitted_at = clock_timestamp()
                        WHERE bundle_key = :bundle AND number = :number""").param("bundle", bundleKey).param("number", number).update();
    }

    @Override
    public List<Timed> timeline(List<String> bundleKeys, Instant now) {
        if (bundleKeys.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT b.level, l.bundle_key, l.number, l.effective_from, v.key, v.value
                        FROM policy_live l
                        JOIN policy_bundle b ON b.bundle_key = l.bundle_key
                        JOIN policy_value v ON v.bundle_key = l.bundle_key AND v.number = l.number
                        WHERE l.bundle_key IN (:keys) AND (l.effective_from > :now OR l.effective_from = (
                            SELECT max(x.effective_from) FROM policy_live x
                            WHERE x.bundle_key = l.bundle_key AND x.effective_from <= :now))
                        ORDER BY l.bundle_key, l.effective_from, v.key""")
                .param("keys", bundleKeys)
                .param("now", Sql.at(now))
                .query((row, n) -> new Timed(
                        Sql.instant(row, "effective_from"),
                        new Statement(
                                Level.valueOf(row.getString("level")),
                                row.getString("bundle_key"),
                                row.getInt("number"),
                                PolicyKey.of(row.getString("key")),
                                row.getString("value"))))
                .list();
    }

    @Override
    public List<Statement> statements(List<String> bundleKeys, Instant at) {
        if (bundleKeys.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT b.level, v.bundle_key, v.number, v.key, v.value
                        FROM policy_bundle b
                        JOIN LATERAL (SELECT l.number FROM policy_live l
                            WHERE l.bundle_key = b.bundle_key AND l.effective_from <= :at
                            ORDER BY l.effective_from DESC LIMIT 1) live ON true
                        JOIN policy_value v ON v.bundle_key = b.bundle_key AND v.number = live.number
                        WHERE b.bundle_key IN (:keys)
                        ORDER BY v.bundle_key, v.key""")
                .param("at", Sql.at(at))
                .param("keys", bundleKeys)
                .query((row, n) -> new Statement(
                        Level.valueOf(row.getString("level")),
                        row.getString("bundle_key"),
                        row.getInt("number"),
                        PolicyKey.of(row.getString("key")),
                        row.getString("value")))
                .list();
    }

    @Override
    public boolean liveAt(String bundleKey, Instant effectiveFrom) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM policy_live
                            WHERE bundle_key = :bundle AND effective_from = :from)""")
                .param("bundle", bundleKey)
                .param("from", Sql.at(effectiveFrom))
                .query(Boolean.class)
                .single();
    }

    @Override
    public Optional<Instant> liveStart(String bundleKey, int number, Instant notBefore) {
        return jdbc.sql("""
                        SELECT effective_from FROM policy_live
                        WHERE bundle_key = :bundle AND number = :number AND effective_from >= :from
                        ORDER BY effective_from DESC LIMIT 1""")
                .param("bundle", bundleKey)
                .param("number", number)
                .param("from", Sql.at(notBefore))
                .query((row, n) -> Sql.instant(row, "effective_from"))
                .optional();
    }

    @Override
    public int publish(
            String bundleKey,
            UUID tenantId,
            int number,
            Instant effectiveFrom,
            String requester,
            String approver,
            String reason) {
        int sequence = event(bundleKey, tenantId, number, "PUBLISHED", effectiveFrom, requester, approver, reason);
        jdbc.sql("""
                        INSERT INTO policy_live (bundle_key, effective_from, number, tenant_id)
                        VALUES (:bundle, :from, :number, :tenant)""")
                .param("bundle", bundleKey)
                .param("from", Sql.at(effectiveFrom))
                .param("number", number)
                .param("tenant", tenantId, Types.OTHER)
                .update();
        return sequence;
    }

    @Override
    public int withdraw(
            String bundleKey, UUID tenantId, int number, Instant effectiveFrom, String requester, String reason) {
        jdbc.sql("DELETE FROM policy_live WHERE bundle_key = :bundle AND effective_from = :from")
                .param("bundle", bundleKey)
                .param("from", Sql.at(effectiveFrom))
                .update();
        return event(bundleKey, tenantId, number, "WITHDRAWN", effectiveFrom, requester, null, reason);
    }

    private int event(
            String bundleKey,
            UUID tenantId,
            int number,
            String event,
            Instant effectiveFrom,
            String requester,
            String approver,
            String reason) {
        int sequence = jdbc.sql(
                        "SELECT coalesce(max(sequence), 0) + 1 FROM policy_publication WHERE bundle_key = :bundle")
                .param("bundle", bundleKey)
                .query(Integer.class)
                .single();
        jdbc.sql("""
                        INSERT INTO policy_publication (bundle_key, sequence, number, tenant_id, event, effective_from,
                            requested_by, approved_by, reason, registry_version)
                        VALUES (:bundle, :sequence, :number, :tenant, :event, :from, :requester, :approver, :reason,
                            :registry)""")
                .param("bundle", bundleKey)
                .param("sequence", sequence)
                .param("number", number)
                .param("tenant", tenantId, Types.OTHER)
                .param("event", event)
                .param("from", Sql.at(effectiveFrom))
                .param("requester", requester)
                .param("approver", approver, Types.VARCHAR)
                .param("reason", reason)
                .param("registry", PolicyKey.REGISTRY_VERSION)
                .update();
        return sequence;
    }
}

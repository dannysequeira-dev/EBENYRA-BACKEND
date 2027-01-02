package com.ebenyra.identity.adapter.out.persistence;

import static com.ebenyra.identity.adapter.out.persistence.Sql.instant;
import static com.ebenyra.identity.adapter.out.persistence.Sql.time;

import com.ebenyra.identity.application.port.Attempts;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcAttempts implements Attempts {

    private static final String FAILED = "SELECT count(*) AS n, max(at) AS last FROM attempt "
            + "WHERE kind = 'PASSWORD' AND outcome IN ('PENDING', 'FAILED') AND at > ? ";

    private final JdbcClient db;

    public JdbcAttempts(JdbcClient db) {
        this.db = db;
    }

    @Override
    public void lock(String nameKey) {
        db.sql("SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended(?, 0))) AS held")
                .param(nameKey)
                .query(Integer.class)
                .single();
    }

    /** A success of the pair ends what was counted against it before. */
    @Override
    public Failures ofPair(String nameKey, String sourceKey, Instant since) {
        return db.sql(FAILED + "AND device IS NULL AND name_key = ? AND source_key = ? AND at > coalesce("
                        + "(SELECT max(at) FROM attempt WHERE kind = 'PASSWORD' AND outcome = 'SUCCEEDED' "
                        + "AND name_key = ? AND source_key = ?), '-infinity')")
                .params(time(since), nameKey, sourceKey, nameKey, sourceKey)
                .query((row, index) -> new Failures(row.getInt("n"), instant(row, "last")))
                .single();
    }

    @Override
    public Failures ofName(String nameKey, Instant since) {
        return db.sql(FAILED + "AND device IS NULL AND name_key = ?")
                .params(time(since), nameKey)
                .query((row, index) -> new Failures(row.getInt("n"), instant(row, "last")))
                .single();
    }

    @Override
    public Failures ofDevice(String device, Instant since) {
        return db.sql(FAILED + "AND device = ?")
                .params(time(since), device)
                .query((row, index) -> new Failures(row.getInt("n"), instant(row, "last")))
                .single();
    }

    @Override
    public int failuresOfSource(String sourceKey, Instant since) {
        return unsuccessful("source_key", sourceKey, since);
    }

    @Override
    public int failuresOfRealm(String realmKey, Instant since) {
        return unsuccessful("realm_key", realmKey, since);
    }

    @Override
    public int failuresOfNet(String netKey, Instant since) {
        return unsuccessful("net_key", netKey, since);
    }

    @Override
    public int requestsOfNet(String kind, String netKey, Instant since) {
        return requests(kind, "net_key", netKey, since);
    }

    @Override
    public int failures(String kind, String nameKey, Instant since) {
        return db.sql("SELECT count(*) FROM attempt WHERE kind = ? AND name_key = ? "
                        + "AND outcome IN ('PENDING', 'FAILED') AND at > ?")
                .params(kind, nameKey, time(since))
                .query(Integer.class)
                .single();
    }

    /** The column is one of two constants of this class, never an input. */
    private int unsuccessful(String column, String key, Instant since) {
        return db.sql("SELECT count(*) FROM attempt WHERE kind IN ('PASSWORD', 'FACTOR') "
                        + "AND outcome IN ('PENDING', 'FAILED') AND " + column + " = ? AND at > ?")
                .params(key, time(since))
                .query(Integer.class)
                .single();
    }

    @Override
    public int requestsOfName(String kind, String nameKey, Instant since) {
        return requests(kind, "name_key", nameKey, since);
    }

    @Override
    public int requestsOfSource(String kind, String sourceKey, Instant since) {
        return requests(kind, "source_key", sourceKey, since);
    }

    @Override
    public int requestsOfRealm(String kind, String realmKey, Instant since) {
        return requests(kind, "realm_key", realmKey, since);
    }

    private int requests(String kind, String column, String key, Instant since) {
        return db.sql("SELECT count(*) FROM attempt WHERE kind = ? AND " + column + " = ? AND at > ?")
                .params(kind, key, time(since))
                .query(Integer.class)
                .single();
    }

    @Override
    public void reserve(Reservation reservation) {
        db.sql("INSERT INTO attempt (id, kind, realm_key, name_key, source_key, net_key, device, at, outcome) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PENDING')")
                .params(
                        reservation.id(),
                        reservation.kind(),
                        reservation.realmKey(),
                        reservation.nameKey(),
                        reservation.sourceKey(),
                        reservation.netKey(),
                        reservation.device(),
                        time(reservation.at()))
                .update();
    }

    @Override
    public int factorFailures(String key, Instant since) {
        return db.sql("SELECT count(*) FROM attempt WHERE kind = 'FACTOR' AND outcome = 'FAILED' AND name_key = ? "
                        + "AND at > ?")
                .params(key, time(since))
                .query(Integer.class)
                .single();
    }

    @Override
    public int factorFailuresOfDevice(String device, Instant since) {
        return db.sql("SELECT count(*) FROM attempt WHERE kind = 'FACTOR' AND outcome = 'FAILED' AND device = ? "
                        + "AND at > ?")
                .params(device, time(since))
                .query(Integer.class)
                .single();
    }

    @Override
    public void forgiveFactorFailures(String key) {
        db.sql("UPDATE attempt SET outcome = 'VOID' WHERE kind = 'FACTOR' AND name_key = ?")
                .param(key)
                .update();
    }

    @Override
    public void resolve(UUID id, String outcome) {
        db.sql("UPDATE attempt SET outcome = ? WHERE id = ?")
                .params(outcome, id)
                .update();
    }

    @Override
    public void countRefusal(String reason, Instant now) {
        db.sql("INSERT INTO refusal_count AS r (minute, reason, count) VALUES (?, ?, 1) "
                        + "ON CONFLICT (minute, reason) DO UPDATE SET count = r.count + 1")
                .params(time(now.truncatedTo(ChronoUnit.MINUTES)), reason)
                .update();
    }

    @Override
    public long refusals(String reason, Instant since) {
        return db.sql("SELECT coalesce(sum(count), 0) FROM refusal_count WHERE reason = ? AND minute >= ?")
                .params(reason, time(since))
                .query(Long.class)
                .single();
    }

    @Override
    public int purge(Instant before) {
        return db.sql("DELETE FROM attempt WHERE at < ?").param(time(before)).update();
    }
}

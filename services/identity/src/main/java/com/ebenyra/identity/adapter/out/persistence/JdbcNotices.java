package com.ebenyra.identity.adapter.out.persistence;

import static com.ebenyra.identity.adapter.out.persistence.Sql.instant;
import static com.ebenyra.identity.adapter.out.persistence.Sql.time;

import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Notices;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcNotices implements Notices {

    private record Claimed(UUID id, UUID subjectId, Mailer.Kind kind, String host) {}

    private final JdbcClient db;

    public JdbcNotices(JdbcClient db) {
        this.db = db;
    }

    @Override
    public void queue(UUID subjectId, Mailer.Kind kind, String host, int priority, Instant now) {
        db.sql("INSERT INTO notice (id, subject_id, tenant_id, kind, host, priority, created_at, next_at) "
                        + "SELECT ?, s.id, r.tenant_id, ?, ?, ?, ?, ? FROM subject s JOIN realm r ON r.id = s.realm_id "
                        + "WHERE s.id = ?")
                .params(UUID.randomUUID(), kind.name(), host, priority, time(now), time(now), subjectId)
                .update();
    }

    /** The wait doubles from ten seconds to one hour. */
    @Override
    public List<Due> claim(Instant now, int perTenant, int limit) {
        List<Claimed> claimed = db.sql("WITH due AS (SELECT id, priority, created_at, row_number() OVER "
                        + "(PARTITION BY tenant_id ORDER BY priority, created_at, id) AS n FROM notice "
                        + "WHERE sent_at IS NULL AND next_at <= ?) "
                        + "UPDATE notice SET attempts = attempts + 1, next_at = ?::timestamptz "
                        + "+ make_interval(secs => least(3600, 10 * power(2, least(attempts, 9)))) "
                        + "WHERE id IN (SELECT id FROM due WHERE n <= ? ORDER BY priority, created_at, id LIMIT ?) "
                        + "AND sent_at IS NULL AND next_at <= ? RETURNING id, subject_id, kind, host")
                .params(time(now), time(now), perTenant, limit, time(now))
                .query((row, index) -> new Claimed(
                        row.getObject("id", UUID.class),
                        row.getObject("subject_id", UUID.class),
                        Mailer.Kind.valueOf(row.getString("kind")),
                        row.getString("host")))
                .list();
        List<Due> due = new ArrayList<>();
        for (Claimed notice : claimed) {
            Optional<String> address = db.sql("SELECT email FROM login_name WHERE subject_id = ?")
                    .param(notice.subjectId())
                    .query(String.class)
                    .optional();
            if (address.isPresent()) {
                due.add(new Due(notice.id(), address.get(), notice.kind(), notice.host()));
            } else {
                sent(notice.id(), now);
            }
        }
        return due;
    }

    @Override
    public void sent(UUID id, Instant now) {
        db.sql("UPDATE notice SET sent_at = ? WHERE id = ?")
                .params(time(now), id)
                .update();
    }

    @Override
    public Duration oldestPending(Instant now) {
        return db.sql("SELECT coalesce(min(created_at), ?) AS oldest FROM notice WHERE sent_at IS NULL")
                .param(time(now))
                .query((row, index) -> Duration.between(instant(row, "oldest"), now))
                .single();
    }
}

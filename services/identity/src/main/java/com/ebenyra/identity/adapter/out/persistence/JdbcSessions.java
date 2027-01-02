package com.ebenyra.identity.adapter.out.persistence;

import static com.ebenyra.identity.adapter.out.persistence.Sql.instant;
import static com.ebenyra.identity.adapter.out.persistence.Sql.time;

import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.domain.Assurance;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcSessions implements Sessions {

    private final JdbcClient db;

    public JdbcSessions(JdbcClient db) {
        this.db = db;
    }

    @Override
    public void create(Session session, String handleDigest) {
        db.sql("INSERT INTO session (id, handle_digest, subject_id, realm_id, host, domain_id, assurance, "
                        + "authenticated_at, created_at, last_activity_at, idle_seconds, expires_at, epoch, restricted) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        session.id(),
                        handleDigest,
                        session.subjectId(),
                        session.realmId(),
                        session.host(),
                        session.domainId(),
                        session.assurance().name(),
                        time(session.authenticatedAt()),
                        time(session.createdAt()),
                        time(session.lastActivityAt()),
                        session.idleSeconds(),
                        time(session.expiresAt()),
                        session.epoch(),
                        session.restricted())
                .update();
    }

    @Override
    public Optional<Session> find(String handleDigest) {
        return db.sql("SELECT * FROM session WHERE handle_digest = ?")
                .param(handleDigest)
                .query(JdbcSessions::session)
                .optional();
    }

    @Override
    public Optional<Session> byId(UUID id) {
        return db.sql("SELECT * FROM session WHERE id = ?")
                .param(id)
                .query(JdbcSessions::session)
                .optional();
    }

    @Override
    public List<Session> live(UUID subjectId) {
        return db.sql("SELECT * FROM session WHERE subject_id = ? AND ended_at IS NULL ORDER BY created_at, id")
                .param(subjectId)
                .query(JdbcSessions::session)
                .list();
    }

    @Override
    public void touch(UUID id, Instant now) {
        db.sql("UPDATE session SET last_activity_at = ? WHERE id = ? AND ended_at IS NULL")
                .params(time(now), id)
                .update();
    }

    @Override
    public void rotateHandle(UUID id, String handleDigest) {
        db.sql("UPDATE session SET handle_digest = ? WHERE id = ? AND ended_at IS NULL")
                .params(handleDigest, id)
                .update();
    }

    @Override
    public void reauthenticated(UUID id, Assurance assurance, Instant now) {
        db.sql("UPDATE session SET assurance = ?, authenticated_at = ?, last_activity_at = ?, restricted = false "
                        + "WHERE id = ? AND ended_at IS NULL")
                .params(assurance.name(), time(now), time(now), id)
                .update();
    }

    @Override
    public void confirmedAgain(UUID id, Instant now) {
        db.sql("UPDATE session SET authenticated_at = ?, last_activity_at = ? WHERE id = ? AND ended_at IS NULL")
                .params(time(now), time(now), id)
                .update();
    }

    @Override
    public void purge(Instant now, Instant endedBefore) {
        db.sql("UPDATE session SET ended_at = ?, end_reason = 'ABSOLUTE_LIMIT' WHERE ended_at IS NULL "
                        + "AND expires_at <= ?")
                .params(time(now), time(now))
                .update();
        db.sql("DELETE FROM session WHERE ended_at <= ?")
                .param(time(endedBefore))
                .update();
        db.sql("DELETE FROM device WHERE expires_at <= ?").param(time(now)).update();
        db.sql("DELETE FROM federated_flow WHERE expires_at <= ?")
                .param(time(now))
                .update();
    }

    @Override
    public boolean end(UUID id, String reason, Instant now) {
        return db.sql("UPDATE session SET ended_at = ?, end_reason = ? WHERE id = ? AND ended_at IS NULL")
                        .params(time(now), reason, id)
                        .update()
                == 1;
    }

    @Override
    public boolean endIfIdleSince(UUID id, Instant lastActivityAt, String reason, Instant now) {
        return db.sql("UPDATE session SET ended_at = ?, end_reason = ? WHERE id = ? AND ended_at IS NULL "
                                + "AND last_activity_at = ?")
                        .params(time(now), reason, id, time(lastActivityAt))
                        .update()
                == 1;
    }

    @Override
    public int endAll(UUID subjectId, UUID except, String reason, Instant now) {
        return db.sql("UPDATE session SET ended_at = ?, end_reason = ? WHERE subject_id = ? AND ended_at IS NULL "
                        + "AND id IS DISTINCT FROM ?::uuid")
                .params(time(now), reason, subjectId, except)
                .update();
    }

    @Override
    public int endEverything(String reason, Instant now) {
        return db.sql("UPDATE session SET ended_at = ?, end_reason = ? WHERE ended_at IS NULL")
                .params(time(now), reason)
                .update();
    }

    @Override
    public boolean knownDevice(String digest, UUID subjectId, String host, Instant now) {
        return db.sql("SELECT count(*) FROM device WHERE digest = ? AND subject_id = ? "
                                + "AND host = coalesce(?, '') AND expires_at > ?")
                        .params(digest, subjectId, host, time(now))
                        .query(Long.class)
                        .single()
                > 0;
    }

    @Override
    public void rememberDevice(
            String digest, UUID subjectId, UUID realmId, String host, Instant now, Instant until, int keep) {
        db.sql("INSERT INTO device (digest, subject_id, realm_id, host, created_at, expires_at) "
                        + "VALUES (?, ?, ?, coalesce(?, ''), ?, ?)")
                .params(digest, subjectId, realmId, host, time(now), time(until))
                .update();
        db.sql("DELETE FROM device WHERE subject_id = ? AND digest NOT IN "
                        + "(SELECT digest FROM device WHERE subject_id = ? ORDER BY created_at DESC, digest LIMIT ?)")
                .params(subjectId, subjectId, keep)
                .update();
    }

    @Override
    public void forgetDevice(String digest) {
        db.sql("DELETE FROM device WHERE digest = ?").param(digest).update();
    }

    @Override
    public void forgetDevices(UUID subjectId) {
        db.sql("DELETE FROM device WHERE subject_id = ?").param(subjectId).update();
    }

    @Override
    public void forgetEveryDevice() {
        db.sql("DELETE FROM device").update();
    }

    private static Session session(ResultSet row, int index) throws SQLException {
        return new Session(
                row.getObject("id", UUID.class),
                row.getObject("subject_id", UUID.class),
                row.getObject("realm_id", UUID.class),
                row.getString("host"),
                row.getObject("domain_id", UUID.class),
                Assurance.valueOf(row.getString("assurance")),
                instant(row, "authenticated_at"),
                instant(row, "created_at"),
                instant(row, "last_activity_at"),
                row.getInt("idle_seconds"),
                instant(row, "expires_at"),
                row.getLong("epoch"),
                row.getObject("ended_at") != null,
                row.getBoolean("restricted"));
    }
}

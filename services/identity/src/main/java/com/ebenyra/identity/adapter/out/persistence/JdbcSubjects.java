package com.ebenyra.identity.adapter.out.persistence;

import static com.ebenyra.identity.adapter.out.persistence.Sql.time;

import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Audience;
import com.ebenyra.identity.domain.SubjectState;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcSubjects implements Subjects {

    private static final String SUBJECT = "SELECT s.id, s.realm_id, s.state, s.version, s.credential_version, n.email "
            + "FROM subject s JOIN login_name n ON n.subject_id = s.id ";

    private final JdbcClient db;

    public JdbcSubjects(JdbcClient db) {
        this.db = db;
    }

    @Override
    public Realm staffRealm() {
        return db.sql("SELECT id FROM realm WHERE audience = 'STAFF'")
                .query((row, index) -> new Realm(row.getObject("id", UUID.class), Audience.STAFF, null))
                .single();
    }

    @Override
    public Optional<Realm> playerRealm(UUID realmId, UUID tenantId) {
        db.sql("INSERT INTO realm (id, audience, tenant_id) VALUES (?, 'PLAYER', ?) ON CONFLICT DO NOTHING")
                .params(realmId, tenantId)
                .update();
        return db.sql("SELECT id FROM realm WHERE id = ? AND tenant_id = ? AND audience = 'PLAYER'")
                .params(realmId, tenantId)
                .query((row, index) -> new Realm(realmId, Audience.PLAYER, tenantId))
                .optional();
    }

    @Override
    public Optional<Subject> verified(UUID realmId, String email) {
        return db.sql(SUBJECT + "WHERE n.realm_id = ? AND n.email = ? AND n.kind = 'LOCAL' "
                        + "AND n.verified_at IS NOT NULL")
                .params(realmId, email)
                .query(JdbcSubjects::subject)
                .optional();
    }

    @Override
    public Optional<Subject> pending(UUID realmId, String email) {
        return db.sql(SUBJECT + "WHERE n.realm_id = ? AND n.email = ? AND n.kind = 'LOCAL' "
                        + "AND n.verified_at IS NULL")
                .params(realmId, email)
                .query(JdbcSubjects::subject)
                .optional();
    }

    @Override
    public void createPending(UUID id, UUID realmId, String email, Instant now, Instant expiresAt) {
        create(id, realmId, email, now, expiresAt, "LOCAL");
    }

    private void create(UUID id, UUID realmId, String email, Instant now, Instant expiresAt, String kind) {
        db.sql("INSERT INTO subject (id, realm_id, state, version, credential_version, created_at, "
                        + "pending_expires_at) VALUES (?, ?, 'PENDING', 1, 1, ?, ?)")
                .params(id, realmId, time(now), time(expiresAt))
                .update();
        db.sql("INSERT INTO login_name (subject_id, realm_id, email, kind) VALUES (?, ?, ?, ?)")
                .params(id, realmId, email, kind)
                .update();
    }

    @Override
    public void renewPending(UUID id, Instant expiresAt) {
        db.sql("UPDATE subject SET pending_expires_at = ? WHERE id = ? AND state = 'PENDING'")
                .params(time(expiresAt), id)
                .update();
    }

    @Override
    public Optional<Subject> find(UUID id) {
        return db.sql(SUBJECT + "WHERE s.id = ?")
                .param(id)
                .query(JdbcSubjects::subject)
                .optional();
    }

    @Override
    public Optional<Subject> lock(UUID id) {
        return db.sql(SUBJECT + "WHERE s.id = ? FOR UPDATE OF s")
                .param(id)
                .query(JdbcSubjects::subject)
                .optional();
    }

    @Override
    public void verifyName(UUID id, Instant now) {
        db.sql("UPDATE login_name SET verified_at = ? WHERE subject_id = ?")
                .params(time(now), id)
                .update();
    }

    @Override
    public long change(UUID id, SubjectState state) {
        return db.sql("UPDATE subject SET state = ?, version = version + 1, "
                        + "pending_expires_at = CASE WHEN ? = 'PENDING' THEN pending_expires_at END "
                        + "WHERE id = ? RETURNING version")
                .params(state.name(), state.name(), id)
                .query(Long.class)
                .single();
    }

    @Override
    public void newCredentialVersion(UUID id) {
        db.sql("UPDATE subject SET credential_version = credential_version + 1 WHERE id = ?")
                .param(id)
                .update();
    }

    @Override
    public Optional<String> passwordHash(UUID subjectId) {
        return db.sql("SELECT hash FROM password_credential WHERE subject_id = ?")
                .param(subjectId)
                .query(String.class)
                .optional();
    }

    @Override
    public void storePassword(UUID subjectId, String hash, String termsVersion, Instant now) {
        db.sql("INSERT INTO password_credential AS p (subject_id, hash, set_at, terms_version) VALUES (?, ?, ?, ?) "
                        + "ON CONFLICT (subject_id) DO UPDATE SET hash = excluded.hash, set_at = excluded.set_at, "
                        + "terms_version = coalesce(excluded.terms_version, p.terms_version)")
                .params(subjectId, hash, time(now), termsVersion)
                .update();
        db.sql("UPDATE subject SET credential_version = credential_version + 1 WHERE id = ?")
                .param(subjectId)
                .update();
    }

    @Override
    public void rehash(UUID subjectId, String oldHash, String newHash) {
        db.sql("UPDATE password_credential SET hash = ? WHERE subject_id = ? AND hash = ?")
                .params(newHash, subjectId, oldHash)
                .update();
    }

    @Override
    public void createToken(
            String digest, String purpose, UUID subjectId, long credentialVersion, long epoch, Instant until) {
        insertToken(digest, purpose, subjectId, credentialVersion, epoch, until, null);
    }

    @Override
    public void createHostToken(
            String digest, String purpose, Subject subject, long epoch, Instant until, String host) {
        insertToken(digest, purpose, subject.id(), subject.credentialVersion(), epoch, until, host);
    }

    private void insertToken(
            String digest,
            String purpose,
            UUID subjectId,
            long credentialVersion,
            long epoch,
            Instant until,
            String host) {
        db.sql("INSERT INTO one_time_token (digest, purpose, subject_id, credential_version, epoch, expires_at, host) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)")
                .params(digest, purpose, subjectId, credentialVersion, epoch, time(until), host)
                .update();
    }

    @Override
    public void createFederatedPending(UUID id, UUID realmId, String hint, Instant now, Instant expiresAt) {
        create(id, realmId, hint, now, expiresAt, "HINT");
    }

    @Override
    public void dropPassword(UUID subjectId) {
        db.sql("DELETE FROM password_credential WHERE subject_id = ?")
                .param(subjectId)
                .update();
        db.sql("UPDATE subject SET credential_version = credential_version + 1 WHERE id = ?")
                .param(subjectId)
                .update();
    }

    @Override
    public void purge(Instant now) {
        db.sql("DELETE FROM one_time_token WHERE consumed_at IS NOT NULL OR expires_at <= ?")
                .param(time(now))
                .update();
        List<UUID> abandoned = db.sql("UPDATE subject SET state = 'EXPIRED', version = version + 1, "
                        + "pending_expires_at = NULL WHERE state = 'PENDING' AND pending_expires_at <= ? RETURNING id")
                .param(time(now))
                .query(UUID.class)
                .list();
        for (UUID id : abandoned) {
            db.sql("DELETE FROM login_name WHERE subject_id = ?").param(id).update();
            db.sql("DELETE FROM external_identity WHERE subject_id = ?")
                    .param(id)
                    .update();
            db.sql("DELETE FROM one_time_token WHERE subject_id = ?").param(id).update();
        }
    }

    @Override
    public Optional<Token> findToken(String digest, String purpose, long epoch, Instant now) {
        return db.sql(
                        "SELECT subject_id, credential_version, host FROM one_time_token WHERE digest = ? AND purpose = ? "
                                + "AND epoch = ? AND consumed_at IS NULL AND expires_at > ?")
                .params(digest, purpose, epoch, time(now))
                .query(JdbcSubjects::token)
                .optional();
    }

    @Override
    public Optional<Token> consumeToken(String digest, String purpose, long epoch, Instant now) {
        return db.sql("UPDATE one_time_token SET consumed_at = ? WHERE digest = ? AND purpose = ? AND epoch = ? "
                        + "AND consumed_at IS NULL AND expires_at > ? RETURNING subject_id, credential_version, host")
                .params(time(now), digest, purpose, epoch, time(now))
                .query(JdbcSubjects::token)
                .optional();
    }

    @Override
    public void voidTokens(UUID subjectId) {
        db.sql("DELETE FROM one_time_token WHERE subject_id = ?")
                .param(subjectId)
                .update();
    }

    @Override
    public int distrustAll() {
        db.sql("DELETE FROM one_time_token").update();
        return db.sql("UPDATE subject SET state = 'RECOVERY_HOLD', version = version + 1 WHERE state = 'ACTIVE'")
                .update();
    }

    private static Subject subject(ResultSet row, int index) throws SQLException {
        return new Subject(
                row.getObject("id", UUID.class),
                row.getObject("realm_id", UUID.class),
                SubjectState.valueOf(row.getString("state")),
                row.getLong("version"),
                row.getLong("credential_version"),
                row.getString("email"));
    }

    private static Token token(ResultSet row, int index) throws SQLException {
        return new Token(
                row.getObject("subject_id", UUID.class), row.getLong("credential_version"), row.getString("host"));
    }
}

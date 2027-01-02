package com.ebenyra.identity.adapter.out.persistence;

import static com.ebenyra.identity.adapter.out.persistence.Sql.time;

import com.ebenyra.identity.application.port.PasskeyStore;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcPasskeys implements PasskeyStore {

    private final JdbcClient db;

    public JdbcPasskeys(JdbcClient db) {
        this.db = db;
    }

    @Override
    public List<UUID> of(UUID subjectId) {
        return db.sql("SELECT id FROM passkey WHERE subject_id = ? ORDER BY created_at, id")
                .param(subjectId)
                .query(UUID.class)
                .list();
    }

    @Override
    public boolean save(UUID id, UUID subjectId, byte[] credentialId, byte[] data, long signCount, Instant now) {
        return db.sql("INSERT INTO passkey (id, subject_id, credential_id, data, sign_count, created_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (credential_id) DO NOTHING")
                        .params(id, subjectId, credentialId, data, signCount, time(now))
                        .update()
                == 1;
    }

    @Override
    public Optional<Passkey> byCredential(byte[] credentialId) {
        return db.sql("SELECT id, subject_id, data, sign_count FROM passkey WHERE credential_id = ?")
                .param(credentialId)
                .query((row, index) -> new Passkey(
                        row.getObject("id", UUID.class),
                        row.getObject("subject_id", UUID.class),
                        row.getBytes("data"),
                        row.getLong("sign_count")))
                .optional();
    }

    @Override
    public boolean used(UUID id, long signCount) {
        return db.sql("UPDATE passkey SET sign_count = ? WHERE id = ? "
                                + "AND (sign_count < ? OR (sign_count = 0 AND ? = 0))")
                        .params(signCount, id, signCount, signCount)
                        .update()
                == 1;
    }

    @Override
    public void dropAll(UUID subjectId) {
        db.sql("DELETE FROM passkey WHERE subject_id = ?").param(subjectId).update();
    }

    @Override
    public void dropOthers(UUID subjectId, UUID kept) {
        db.sql("DELETE FROM passkey WHERE subject_id = ? AND id <> ?")
                .params(subjectId, kept)
                .update();
    }

    @Override
    public void drop(UUID id, UUID subjectId) {
        db.sql("DELETE FROM passkey WHERE id = ? AND subject_id = ?")
                .params(id, subjectId)
                .update();
    }

    @Override
    public void challenge(String digest, String purpose, UUID subjectId, long epoch, Instant until) {
        db.sql("INSERT INTO passkey_challenge (digest, purpose, subject_id, epoch, expires_at) VALUES (?, ?, ?, ?, ?)")
                .params(digest, purpose, subjectId, epoch, time(until))
                .update();
    }

    @Override
    public boolean consume(String digest, String purpose, UUID subjectId, long epoch, Instant now) {
        return db.sql("DELETE FROM passkey_challenge WHERE digest = ? AND purpose = ? "
                                + "AND subject_id IS NOT DISTINCT FROM ?::uuid AND epoch = ? AND expires_at > ?")
                        .params(digest, purpose, subjectId, epoch, time(now))
                        .update()
                == 1;
    }

    @Override
    public void purge(Instant now) {
        db.sql("DELETE FROM passkey_challenge WHERE expires_at <= ?")
                .param(time(now))
                .update();
    }
}

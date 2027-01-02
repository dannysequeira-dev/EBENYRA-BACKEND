package com.ebenyra.identity.adapter.out.persistence;

import static com.ebenyra.identity.adapter.out.persistence.Sql.time;

import com.ebenyra.identity.application.port.Factors;
import com.ebenyra.identity.application.port.SecretSealer;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcFactors implements Factors {

    private final JdbcClient db;

    public JdbcFactors(JdbcClient db) {
        this.db = db;
    }

    @Override
    public Optional<SecretSealer.Sealed> confirmed(UUID subjectId) {
        return db.sql("SELECT secret AS bytes, key_version AS version FROM totp_factor "
                        + "WHERE subject_id = ? AND secret IS NOT NULL")
                .param(subjectId)
                .query((row, index) -> new SecretSealer.Sealed(row.getBytes("bytes"), row.getInt("version")))
                .optional();
    }

    @Override
    public Optional<SecretSealer.Sealed> pending(UUID subjectId) {
        return db.sql("SELECT pending_secret AS bytes, pending_key_version AS version FROM totp_factor "
                        + "WHERE subject_id = ? AND pending_secret IS NOT NULL")
                .param(subjectId)
                .query((row, index) -> new SecretSealer.Sealed(row.getBytes("bytes"), row.getInt("version")))
                .optional();
    }

    @Override
    public void savePending(UUID subjectId, SecretSealer.Sealed secret) {
        db.sql("INSERT INTO totp_factor (subject_id, pending_secret, pending_key_version) VALUES (?, ?, ?) "
                        + "ON CONFLICT (subject_id) DO UPDATE SET pending_secret = excluded.pending_secret, "
                        + "pending_key_version = excluded.pending_key_version")
                .params(subjectId, secret.bytes(), secret.keyVersion())
                .update();
    }

    @Override
    public void confirm(UUID subjectId, long step, Instant now) {
        db.sql("UPDATE totp_factor SET secret = pending_secret, key_version = pending_key_version, "
                        + "confirmed_at = ?, last_step = ?, pending_secret = NULL, pending_key_version = NULL "
                        + "WHERE subject_id = ? AND pending_secret IS NOT NULL")
                .params(time(now), step, subjectId)
                .update();
    }

    @Override
    public boolean useStep(UUID subjectId, long step) {
        return db.sql("UPDATE totp_factor SET last_step = ? WHERE subject_id = ? AND last_step < ?")
                        .params(step, subjectId, step)
                        .update()
                == 1;
    }

    @Override
    public void storeCodes(UUID subjectId, List<String> digests) {
        db.sql("DELETE FROM recovery_code WHERE subject_id = ?")
                .param(subjectId)
                .update();
        for (String digest : digests) {
            db.sql("INSERT INTO recovery_code (subject_id, digest) VALUES (?, ?)")
                    .params(subjectId, digest)
                    .update();
        }
    }

    @Override
    public boolean useCode(UUID subjectId, String digest, Instant now) {
        return db.sql("UPDATE recovery_code SET used_at = ? WHERE subject_id = ? AND digest = ? AND used_at IS NULL")
                        .params(time(now), subjectId, digest)
                        .update()
                == 1;
    }

    @Override
    public void drop(UUID subjectId) {
        db.sql("DELETE FROM recovery_code WHERE subject_id = ?")
                .param(subjectId)
                .update();
        db.sql("DELETE FROM totp_factor WHERE subject_id = ?").param(subjectId).update();
    }
}

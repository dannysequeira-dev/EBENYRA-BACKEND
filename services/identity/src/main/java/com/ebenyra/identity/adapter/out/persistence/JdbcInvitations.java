package com.ebenyra.identity.adapter.out.persistence;

import static com.ebenyra.identity.adapter.out.persistence.Sql.time;

import com.ebenyra.identity.application.port.Invitations;
import com.ebenyra.identity.application.port.SecretSealer;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcInvitations implements Invitations {

    private final JdbcClient db;

    public JdbcInvitations(JdbcClient db) {
        this.db = db;
    }

    @Override
    public void create(Invitation invitation, String tokenDigest, long epoch, Instant now, Instant until) {
        db.sql("INSERT INTO invitation (id, token_digest, tenant_id, email, grants, inviter_id, bootstrap, created_at, "
                        + "expires_at, epoch) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        invitation.id(),
                        tokenDigest,
                        invitation.tenantId(),
                        invitation.email(),
                        String.join(",", invitation.grants()),
                        invitation.inviter(),
                        invitation.bootstrap(),
                        time(now),
                        time(until),
                        epoch)
                .update();
    }

    @Override
    public Optional<Invitation> waiting(String tokenDigest, long epoch, Instant now) {
        return db.sql("SELECT id, tenant_id, email, grants, inviter_id, secret, key_version FROM invitation "
                        + "WHERE token_digest = ? AND epoch = ? AND expires_at > ? AND accepted_at IS NULL "
                        + "AND voided_at IS NULL FOR UPDATE")
                .params(tokenDigest, epoch, time(now))
                .query((row, index) -> {
                    byte[] secret = row.getBytes("secret");
                    return new Invitation(
                            row.getObject("id", UUID.class),
                            row.getObject("tenant_id", UUID.class),
                            row.getString("email"),
                            List.of(row.getString("grants").split(",")),
                            row.getObject("inviter_id", UUID.class),
                            secret == null ? null : new SecretSealer.Sealed(secret, row.getInt("key_version")));
                })
                .optional();
    }

    @Override
    public void prepare(UUID id, SecretSealer.Sealed secret) {
        db.sql("UPDATE invitation SET secret = ?, key_version = ? WHERE id = ?")
                .params(secret.bytes(), secret.keyVersion(), id)
                .update();
    }

    @Override
    public void accepted(UUID id, UUID subjectId, Instant now) {
        db.sql("UPDATE invitation SET accepted_at = ?, subject_id = ?, secret = NULL, key_version = NULL WHERE id = ?")
                .params(time(now), subjectId, id)
                .update();
    }

    @Override
    public void voided(UUID id, Instant now) {
        db.sql("UPDATE invitation SET voided_at = ?, secret = NULL, key_version = NULL WHERE id = ?")
                .params(time(now), id)
                .update();
    }

    @Override
    public boolean useStatement(UUID statementId, String purpose, long epoch, Instant now) {
        return db.sql("INSERT INTO bootstrap_use (statement_id, purpose, epoch, used_at) VALUES (?, ?, ?, ?) "
                                + "ON CONFLICT DO NOTHING")
                        .params(statementId, purpose, epoch, time(now))
                        .update()
                == 1;
    }

    @Override
    public int statementsUsedSince(Instant since) {
        return db.sql("SELECT count(*) FROM bootstrap_use WHERE used_at > ?")
                .param(time(since))
                .query(Integer.class)
                .single();
    }

    @Override
    public List<UUID> usableAdministrators() {
        return db.sql("SELECT DISTINCT s.id FROM invitation i JOIN subject s ON s.id = i.subject_id "
                        + "WHERE i.bootstrap AND s.state = 'ACTIVE' AND (EXISTS (SELECT 1 FROM totp_factor f "
                        + "WHERE f.subject_id = s.id AND f.secret IS NOT NULL) "
                        + "OR EXISTS (SELECT 1 FROM passkey p WHERE p.subject_id = s.id))")
                .query(UUID.class)
                .list();
    }

    @Override
    public void purge(Instant now) {
        db.sql("DELETE FROM invitation WHERE accepted_at IS NULL AND expires_at <= ?")
                .param(time(now))
                .update();
    }
}

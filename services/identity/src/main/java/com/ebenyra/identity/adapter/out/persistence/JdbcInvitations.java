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
                        + "expires_at, epoch, approver_id, reset_subject, handover_digest, reset_version) VALUES (?, ?, ?, ?, ?, ?, ?, "
                        + "?, ?, ?, ?, ?, ?, (SELECT credential_version FROM subject WHERE id = ?))")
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
                        epoch,
                        invitation.approver(),
                        invitation.resetSubject(),
                        invitation.handoverDigest(),
                        invitation.resetSubject())
                .update();
    }

    private static final String WAITING = "SELECT id, tenant_id, email, grants, inviter_id, approver_id, "
            + "reset_subject, handover_digest, secret, key_version FROM invitation WHERE token_digest = ? AND epoch = ? "
            + "AND expires_at > ? AND accepted_at IS NULL AND voided_at IS NULL "
            // A reset is accepted only for the subject as the reset left it.
            + "AND (reset_subject IS NULL OR EXISTS (SELECT 1 FROM subject s WHERE s.id = reset_subject "
            + "AND s.state = 'LOCKED' AND s.credential_version = reset_version))";

    @Override
    public Optional<Invitation> peek(String tokenDigest, long epoch, Instant now) {
        return read(WAITING, tokenDigest, epoch, now);
    }

    @Override
    public Optional<Invitation> waiting(String tokenDigest, long epoch, Instant now) {
        return read(WAITING + " FOR UPDATE", tokenDigest, epoch, now);
    }

    private Optional<Invitation> read(String sql, String tokenDigest, long epoch, Instant now) {
        return db.sql(sql)
                .params(tokenDigest, epoch, time(now))
                .query((row, index) -> {
                    byte[] secret = row.getBytes("secret");
                    return new Invitation(
                            row.getObject("id", UUID.class),
                            row.getObject("tenant_id", UUID.class),
                            row.getString("email"),
                            List.of(row.getString("grants").split(",")),
                            row.getObject("inviter_id", UUID.class),
                            row.getObject("approver_id", UUID.class),
                            row.getObject("reset_subject", UUID.class),
                            row.getString("handover_digest"),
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
    public void voidResets(UUID subjectId, Instant now) {
        db.sql("UPDATE invitation SET voided_at = ?, secret = NULL, key_version = NULL "
                        + "WHERE reset_subject = ? AND accepted_at IS NULL AND voided_at IS NULL")
                .params(time(now), subjectId)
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
    public void purge(Instant now) {
        db.sql("DELETE FROM invitation WHERE accepted_at IS NULL AND expires_at <= ?")
                .param(time(now))
                .update();
    }
}

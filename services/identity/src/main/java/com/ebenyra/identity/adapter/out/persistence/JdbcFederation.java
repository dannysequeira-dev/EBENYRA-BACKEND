package com.ebenyra.identity.adapter.out.persistence;

import static com.ebenyra.identity.adapter.out.persistence.Sql.instant;
import static com.ebenyra.identity.adapter.out.persistence.Sql.time;

import com.ebenyra.identity.application.port.Federation;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcFederation implements Federation {

    private final JdbcClient db;

    public JdbcFederation(JdbcClient db) {
        this.db = db;
    }

    @Override
    public Optional<UUID> subjectOf(UUID realmId, String issuer, String externalSubject) {
        return db.sql("SELECT subject_id FROM external_identity WHERE realm_id = ? AND issuer = ? "
                        + "AND external_subject = ?")
                .params(realmId, issuer, externalSubject)
                .query(UUID.class)
                .optional();
    }

    @Override
    public boolean link(Identity identity, UUID realmId, String externalSubject) {
        return db.sql("INSERT INTO external_identity (id, subject_id, realm_id, issuer, external_subject, linked_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (realm_id, issuer, external_subject) "
                                + "DO NOTHING")
                        .params(
                                identity.id(),
                                identity.subjectId(),
                                realmId,
                                identity.issuer(),
                                externalSubject,
                                time(identity.linkedAt()))
                        .update()
                == 1;
    }

    @Override
    public void accepted(UUID subjectId, String termsVersion) {
        db.sql("UPDATE external_identity SET terms_version = ? WHERE subject_id = ?")
                .params(termsVersion, subjectId)
                .update();
    }

    @Override
    public List<Identity> linked(UUID subjectId) {
        return db.sql("SELECT id, subject_id, issuer, linked_at FROM external_identity WHERE subject_id = ? "
                        + "ORDER BY linked_at, id")
                .param(subjectId)
                .query((row, index) -> new Identity(
                        row.getObject("id", UUID.class),
                        row.getObject("subject_id", UUID.class),
                        row.getString("issuer"),
                        instant(row, "linked_at")))
                .list();
    }

    @Override
    public boolean unlink(UUID id, UUID subjectId) {
        return db.sql("DELETE FROM external_identity WHERE id = ? AND subject_id = ?")
                        .params(id, subjectId)
                        .update()
                == 1;
    }

    @Override
    public void start(String stateDigest, Flow flow) {
        db.sql("INSERT INTO federated_flow (state_digest, browser_digest, nonce, verifier, host, purpose, "
                        + "session_digest, expires_at, epoch) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        stateDigest,
                        flow.browserDigest(),
                        flow.nonce(),
                        flow.verifier(),
                        flow.host(),
                        flow.purpose(),
                        flow.sessionDigest(),
                        time(flow.expiresAt()),
                        flow.epoch())
                .update();
    }

    @Override
    public Optional<Flow> consume(String stateDigest, long epoch, Instant now) {
        return db.sql("UPDATE federated_flow SET consumed_at = ? WHERE state_digest = ? AND epoch = ? "
                        + "AND consumed_at IS NULL AND expires_at > ? RETURNING *")
                .params(time(now), stateDigest, epoch, time(now))
                .query((row, index) -> new Flow(
                        row.getString("browser_digest"),
                        row.getString("nonce"),
                        row.getString("verifier"),
                        row.getString("host"),
                        row.getString("purpose"),
                        row.getString("session_digest"),
                        instant(row, "expires_at"),
                        row.getLong("epoch")))
                .optional();
    }
}

package com.ebenyra.tenancypolicy.adapter.out.persistence;

import com.ebenyra.tenancypolicy.application.port.IdentitySource;
import com.ebenyra.tenancypolicy.application.port.IdentityWitness;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcIdentityWitness implements IdentityWitness {

    private static final String STATE = "SELECT epoch, number, digest, strikes, flagged_at IS NOT NULL AS flagged, "
            + "facts_epoch, facts_position FROM identity_witness WHERE id = 1";

    private final JdbcClient db;

    public JdbcIdentityWitness(JdbcClient db) {
        this.db = db;
    }

    @Override
    public State state() {
        return read(STATE);
    }

    @Override
    public State lock() {
        return read(STATE + " FOR UPDATE");
    }

    private State read(String sql) {
        return db.sql(sql)
                .query((row, index) -> new State(
                        row.getLong("epoch"),
                        row.getLong("number"),
                        row.getString("digest"),
                        row.getInt("strikes"),
                        row.getBoolean("flagged"),
                        row.getLong("facts_epoch"),
                        row.getLong("facts_position")))
                .single();
    }

    @Override
    public void seen(long epoch, long number, String digest) {
        db.sql("UPDATE identity_witness SET epoch = ?, number = ?, digest = ?, strikes = 0 WHERE id = 1")
                .params(epoch, number, digest)
                .update();
    }

    @Override
    public void differed(int strikes, boolean flag) {
        db.sql("UPDATE identity_witness SET strikes = ?, flagged_at = CASE WHEN ? THEN now() ELSE flagged_at END "
                        + "WHERE id = 1")
                .params(strikes, flag)
                .update();
    }

    @Override
    public void anchor(long epoch, long number, String digest) {
        db.sql("UPDATE identity_witness SET epoch = ?, number = ?, digest = ?, strikes = 0, flagged_at = NULL "
                        + "WHERE id = 1")
                .params(epoch, number, digest)
                .update();
    }

    @Override
    public boolean dismiss(UUID statementId) {
        boolean first = db.sql("INSERT INTO identity_witness_clearing (statement_id, epoch, number, digest) "
                                + "SELECT ?, epoch, number, digest FROM identity_witness WHERE id = 1 "
                                + "ON CONFLICT DO NOTHING")
                        .param(statementId)
                        .update()
                == 1;
        if (first) {
            db.sql("UPDATE identity_witness SET strikes = 0, flagged_at = NULL WHERE id = 1")
                    .update();
        }
        return first;
    }

    @Override
    public void caughtUp() {
        db.sql("UPDATE identity_witness SET copied_at = now() WHERE id = 1").update();
    }

    @Override
    public Instant copiedAt() {
        return db.sql("SELECT copied_at FROM identity_witness WHERE id = 1")
                .query((row, index) -> Optional.ofNullable(row.getObject("copied_at", OffsetDateTime.class))
                        .map(OffsetDateTime::toInstant))
                .single()
                .orElse(null);
    }

    @Override
    public void facts(IdentitySource.Facts page) {
        for (IdentitySource.Fact fact : page.facts()) {
            db.sql("INSERT INTO staff_security_copy (epoch, position, subject_id, type, occurred_at) "
                            + "VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING")
                    .params(page.epoch(), fact.position(), fact.subjectId(), fact.type(), time(fact.occurredAt()))
                    .update();
        }
        db.sql("UPDATE identity_witness SET facts_epoch = ?, facts_position = ? WHERE id = 1")
                .params(page.epoch(), page.nextAfter())
                .update();
    }

    @Override
    public void recovery(IdentitySource.Recovery recovery) {
        for (IdentitySource.Key key : recovery.keys()) {
            db.sql("INSERT INTO tenant_recovery_key_copy (tenant_id, version, public_key, fingerprint) "
                            + "VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING")
                    .params(key.tenantId(), key.version(), key.publicKey(), key.fingerprint())
                    .update();
        }
        for (IdentitySource.Mark mark : recovery.marks()) {
            db.sql("INSERT INTO tenant_mark_copy (tenant_id, marked_at) VALUES (?, ?) ON CONFLICT DO NOTHING")
                    .params(mark.tenantId(), time(mark.markedAt()))
                    .update();
        }
    }

    @Override
    public List<Copied> copies(UUID after, int subjects) {
        return db.sql("SELECT DISTINCT ON (subject_id, type) subject_id, type, epoch, position "
                        + "FROM staff_security_copy WHERE subject_id IN (SELECT DISTINCT subject_id "
                        + "FROM staff_security_copy WHERE subject_id > ? ORDER BY subject_id LIMIT ?) "
                        + "ORDER BY subject_id, type, epoch DESC, position DESC")
                .params(after, subjects)
                .query((row, index) -> new Copied(
                        row.getObject("subject_id", UUID.class),
                        row.getString("type"),
                        row.getLong("epoch"),
                        row.getLong("position")))
                .list();
    }

    @Override
    public List<Witnessed> witnessedKeys() {
        return db.sql("SELECT DISTINCT ON (tenant_id) tenant_id, version, fingerprint FROM tenant_recovery_key_copy "
                        + "ORDER BY tenant_id, version DESC")
                .query((row, index) -> new Witnessed(
                        row.getObject("tenant_id", UUID.class), row.getInt("version"), row.getString("fingerprint")))
                .list();
    }

    @Override
    public List<UUID> witnessedMarks() {
        return db.sql("SELECT tenant_id FROM tenant_mark_copy ORDER BY tenant_id")
                .query((row, index) -> row.getObject("tenant_id", UUID.class))
                .list();
    }

    private static Object time(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}

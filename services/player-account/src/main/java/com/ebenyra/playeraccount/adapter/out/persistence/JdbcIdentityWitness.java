package com.ebenyra.playeraccount.adapter.out.persistence;

import com.ebenyra.playeraccount.application.port.IdentitySource;
import com.ebenyra.playeraccount.application.port.IdentityWitness;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The witness of S02 and the copy of the security facts of players. */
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
        boolean first = db.sql("INSERT INTO witness_clearing (statement_id, epoch, number, digest) "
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
            db.sql("INSERT INTO player_security_copy (epoch, position, subject_id, type, occurred_at) "
                            + "VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING")
                    .params(page.epoch(), fact.position(), fact.subjectId(), fact.type(), time(fact.occurredAt()))
                    .update();
        }
        db.sql("UPDATE identity_witness SET facts_epoch = ?, facts_position = ? WHERE id = 1")
                .params(page.epoch(), page.nextAfter())
                .update();
    }

    @Override
    public List<Copied> copies(UUID after, int subjects) {
        return db.sql("SELECT DISTINCT ON (subject_id, type) subject_id, type, epoch, position "
                        + "FROM player_security_copy WHERE subject_id IN (SELECT DISTINCT subject_id "
                        + "FROM player_security_copy WHERE subject_id > ? ORDER BY subject_id LIMIT ?) "
                        + "ORDER BY subject_id, type, epoch DESC, position DESC")
                .params(after, subjects)
                .query((row, index) -> new Copied(
                        row.getObject("subject_id", UUID.class),
                        row.getString("type"),
                        row.getLong("epoch"),
                        row.getLong("position")))
                .list();
    }

    private static Object time(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}

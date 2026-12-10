package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.recoverycontrol.application.port.BackupCheckpoints;
import com.ebenyra.recoverycontrol.application.port.ManifestReader;
import com.ebenyra.recoverycontrol.domain.BackupCheckpoint;
import com.ebenyra.recoverycontrol.domain.CheckpointSequence;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The manifest is stored as the bytes that were registered and read back through the same canonical
 * reader, so that a damaged row cannot pass as evidence.
 */
@Repository
public class JdbcBackupCheckpoints implements BackupCheckpoints {

    private final JdbcClient jdbc;
    private final ManifestReader manifests;

    public JdbcBackupCheckpoints(JdbcClient jdbc, ManifestReader manifests) {
        this.jdbc = jdbc;
        this.manifests = manifests;
    }

    @Override
    public Optional<BackupCheckpoint> find(String manifestDigest) {
        return jdbc.sql("SELECT * FROM backup_registration WHERE manifest_digest = :digest")
                .param("digest", manifestDigest)
                .query(this::checkpoint)
                .optional();
    }

    @Override
    public Optional<BackupCheckpoint> newest() {
        return jdbc.sql("""
                        SELECT * FROM backup_registration WHERE state = 'REGISTERED'
                        ORDER BY checkpoint_seq DESC LIMIT 1""").query(this::checkpoint).optional();
    }

    @Override
    public Optional<BackupCheckpoint> newestStatingScopes() {
        // The format is the first key of the one encoding of a manifest, so the stored bytes say which it is.
        return jdbc.sql("""
                        SELECT * FROM backup_registration WHERE state = 'REGISTERED'
                            AND position(convert_to('{"format":"ebenyra-backup/3"', 'UTF8') IN manifest) = 1
                        ORDER BY checkpoint_seq DESC LIMIT 1""").query(this::checkpoint).optional();
    }

    @Override
    public Optional<BackupCheckpoint> registeredAt(CheckpointSequence sequence) {
        return jdbc.sql("""
                        SELECT * FROM backup_registration
                        WHERE state = 'REGISTERED' AND checkpoint_seq = :sequence""")
                .param("sequence", sequence.value())
                .query(this::checkpoint)
                .optional();
    }

    @Override
    public void keepPending(byte[] manifest, String manifestDigest, String registrar) {
        jdbc.sql("""
                        INSERT INTO backup_registration (manifest_digest, manifest, state, registered_by)
                        VALUES (:digest, :manifest, 'PENDING', :registrar)""")
                .param("digest", manifestDigest)
                .param("manifest", manifest.clone())
                .param("registrar", registrar)
                .update();
    }

    @Override
    public void markRegistered(
            String manifestDigest, CheckpointSequence sequence, String reportDigest, String verifier) {
        decide(manifestDigest, "REGISTERED", sequence.value(), reportDigest, verifier);
    }

    @Override
    public void markRejected(String manifestDigest, String reportDigest, String verifier) {
        decide(manifestDigest, "REJECTED", null, reportDigest, verifier);
    }

    private void decide(String digest, String state, Long sequence, String reportDigest, String verifier) {
        int updated = jdbc.sql("""
                        UPDATE backup_registration SET state = :state, checkpoint_seq = CAST(:sequence AS bigint),
                            verification_digest = :report, verified_by = :verifier
                        WHERE manifest_digest = :digest AND state = 'PENDING'""")
                .param("state", state)
                .param("sequence", sequence)
                .param("report", reportDigest)
                .param("verifier", verifier)
                .param("digest", digest)
                .update();
        if (updated != 1) {
            throw new IllegalStateException("The registration is no longer pending");
        }
    }

    private BackupCheckpoint checkpoint(ResultSet row, int rowNumber) throws SQLException {
        long sequence = row.getLong("checkpoint_seq");
        Optional<CheckpointSequence> assigned =
                row.wasNull() ? Optional.empty() : Optional.of(new CheckpointSequence(sequence));
        return new BackupCheckpoint(
                manifests.read(row.getBytes("manifest")),
                BackupCheckpoint.State.valueOf(row.getString("state")),
                assigned,
                row.getString("registered_by"));
    }
}

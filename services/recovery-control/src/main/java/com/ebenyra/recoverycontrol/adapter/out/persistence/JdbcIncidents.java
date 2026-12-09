package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.recoverycontrol.application.port.Incidents;
import com.ebenyra.recoverycontrol.domain.CheckpointSequence;
import com.ebenyra.recoverycontrol.domain.EvidenceFreeze;
import com.ebenyra.recoverycontrol.domain.Participant;
import com.ebenyra.recoverycontrol.domain.RecoveryEpoch;
import com.ebenyra.recoverycontrol.domain.RecoveryIncident;
import com.ebenyra.recoverycontrol.domain.RecoveryPhase;
import com.ebenyra.recoverycontrol.domain.ReopeningRecord;
import com.ebenyra.recoverycontrol.domain.RestoreDeclaration;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Each progress column is written alone, and the database allows each only in its phase and only for
 * the incident that the head names.
 */
@Repository
public class JdbcIncidents implements Incidents {

    private final JdbcClient jdbc;

    public JdbcIncidents(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<RecoveryIncident> find(UUID id, RecoveryPhase phase) {
        return jdbc.sql("""
                        SELECT i.*, c.manifest_digest FROM recovery_incident i
                        LEFT JOIN backup_registration c ON c.checkpoint_seq = i.restore_checkpoint_seq
                        WHERE i.incident_id = :id""")
                .param("id", id)
                .query((row, n) -> incident(row, phase))
                .optional();
    }

    @Override
    public void open(RecoveryIncident incident) {
        jdbc.sql("""
                        INSERT INTO recovery_incident (incident_id, epoch, reason, initiated_by, initiated_at)
                        VALUES (:id, :epoch, :reason, :actor, :at)""")
                .param("id", incident.id())
                .param("epoch", incident.epoch().value())
                .param("reason", incident.reason())
                .param("actor", incident.initiatedBy())
                .param("at", Timestamp.from(incident.initiatedAt()))
                .update();
    }

    @Override
    public void keepDeclaration(RecoveryIncident incident) {
        RestoreDeclaration declared = incident.declared();
        Long sequence = declared.checkpoint().equals(CheckpointSequence.NONE)
                ? null
                : declared.checkpoint().value();
        one(jdbc.sql("""
                        UPDATE recovery_incident SET restore_checkpoint_seq = CAST(:sequence AS bigint),
                            restored_services = string_to_array(:services, ','),
                            restore_scopes = CASE WHEN :scopes = '' THEN NULL ELSE string_to_array(:scopes, ',') END,
                            restore_scope_basis = CAST(:basis AS text),
                            restore_expected_scopes = CASE WHEN CAST(:basis AS text) IS NULL THEN NULL
                                WHEN :expected = '' THEN CAST('{}' AS text[])
                                ELSE string_to_array(:expected, ',') END
                        WHERE incident_id = :id""")
                .param("sequence", sequence)
                .param(
                        "services",
                        declared.restored().stream().map(Participant::code).collect(Collectors.joining(",")))
                .param("scopes", declared.scopesText())
                .param(
                        "basis",
                        declared.basis() == RestoreDeclaration.ScopeBasis.NONE
                                ? null
                                : declared.basis().name())
                .param("expected", declared.expectedScopesText())
                .param("id", incident.id())
                .update());
    }

    @Override
    public void keepFreeze(RecoveryIncident incident) {
        one(jdbc.sql("""
                        UPDATE recovery_incident SET evidence_digest = CAST(:digest AS char(64)),
                            control_head_at_freeze = CAST(:head AS text)
                        WHERE incident_id = :id""")
                .param("digest", incident.freeze().map(EvidenceFreeze::digest).orElse(null))
                .param(
                        "head",
                        incident.freeze().map(EvidenceFreeze::controlHead).orElse(null))
                .param("id", incident.id())
                .update());
    }

    @Override
    public Optional<ReopeningRecord> reopening(UUID id) {
        return jdbc.sql("""
                        SELECT i.reopened_log_seq, l.recorded_at FROM recovery_incident i
                        JOIN control_log l ON l.seq = i.reopened_log_seq
                        WHERE i.incident_id = :id""")
                .param("id", id)
                .query((row, n) -> new ReopeningRecord(
                        row.getLong("reopened_log_seq"),
                        row.getTimestamp("recorded_at").toInstant()))
                .optional();
    }

    @Override
    public void keepReopening(RecoveryIncident incident, long logSequence) {
        one(jdbc.sql("UPDATE recovery_incident SET reopened_log_seq = :sequence WHERE incident_id = :id")
                .param("sequence", logSequence)
                .param("id", incident.id())
                .update());
    }

    private static void one(int updated) {
        if (updated != 1) {
            throw new IllegalStateException("The incident is missing");
        }
    }

    private static RecoveryIncident incident(ResultSet row, RecoveryPhase phase) throws SQLException {
        String digest = row.getString("evidence_digest");
        Optional<EvidenceFreeze> freeze = digest == null
                ? Optional.empty()
                : Optional.of(new EvidenceFreeze(digest, row.getString("control_head_at_freeze")));
        return new RecoveryIncident(
                row.getObject("incident_id", UUID.class),
                new RecoveryEpoch(row.getLong("epoch")),
                phase,
                row.getString("reason"),
                row.getString("initiated_by"),
                row.getTimestamp("initiated_at").toInstant(),
                declaration(row),
                freeze);
    }

    private static Optional<RestoreDeclaration> declaration(ResultSet row) throws SQLException {
        Array services = row.getArray("restored_services");
        if (services == null) {
            return Optional.empty();
        }
        long sequence = row.getLong("restore_checkpoint_seq");
        boolean nothing = row.wasNull();
        Array scopes = row.getArray("restore_scopes");
        String basis = row.getString("restore_scope_basis");
        Array expected = row.getArray("restore_expected_scopes");
        return Optional.of(new RestoreDeclaration(
                nothing ? CheckpointSequence.NONE : new CheckpointSequence(sequence),
                nothing ? RestoreDeclaration.ABSENT : row.getString("manifest_digest"),
                Arrays.stream((String[]) services.getArray())
                        .map(code -> Participant.of(code)
                                .orElseThrow(() -> new IllegalStateException("Unknown service " + code)))
                        .collect(Collectors.toSet()),
                scopes == null ? List.of() : List.of((String[]) scopes.getArray()),
                basis == null ? RestoreDeclaration.ScopeBasis.NONE : RestoreDeclaration.ScopeBasis.valueOf(basis),
                expected == null ? List.of() : List.of((String[]) expected.getArray())));
    }
}

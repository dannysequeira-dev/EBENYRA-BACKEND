package com.ebenyra.transactions.dataaccess.restore.adapters;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.dataaccess.restore.entities.EscalationRow;
import com.ebenyra.transactions.dataaccess.restore.mappers.RestoreRowMapper;
import com.ebenyra.transactions.domain.core.entities.Escalation;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.valueobjects.EscalationResolution;
import com.ebenyra.transactions.domain.core.valueobjects.RecordedStep;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification;
import com.ebenyra.transactions.domain.service.ports.dataaccess.RestoreRecords;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** All SQL of the progress of a reassertion. */
@Repository
public class JdbcRestoreRecords implements RestoreRecords {

    private final JdbcClient jdbc;

    public JdbcRestoreRecords(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static String owner(String step) {
        return step.startsWith("LEDGER") ? "ledger" : "wallet";
    }

    @Override
    public List<RecordedStep> recordedSteps(Scope scope) {
        return jdbc.sql("""
                        SELECT r.operation_id, r.step, o.identity_version IS NULL AS legacy
                        FROM step_receipt r JOIN money_operation o ON o.id = r.operation_id
                        WHERE r.step IN ('LEDGER_POST', 'LEDGER_REVERSE', 'WALLET_HOLD', 'WALLET_BIND',
                            'WALLET_CAPTURE', 'WALLET_CREDIT', 'WALLET_RELEASE')
                            AND (CAST(:tenant AS uuid) IS NULL OR o.tenant_id = CAST(:tenant AS uuid))
                            AND (CAST(:book AS uuid) IS NULL OR o.book_id = CAST(:book AS uuid))
                        ORDER BY CASE WHEN r.step LIKE 'LEDGER%' THEN 0 ELSE 1 END,
                            r.recorded_at, r.operation_id, r.step""")
                .param("tenant", scope == null ? null : scope.tenantId())
                .param("book", scope == null ? null : scope.bookId())
                .query((row, n) -> new RecordedStep(
                        row.getObject("operation_id", UUID.class),
                        owner(row.getString("step")),
                        Step.valueOf(row.getString("step")),
                        row.getBoolean("legacy")))
                .list();
    }

    @Override
    public int nextPass(UUID incidentId) {
        // A pass that was interrupted after it examined operations has no restore_pass yet, but its number is taken.
        return jdbc.sql("""
                        SELECT greatest(
                            (SELECT coalesce(max(pass), 0) FROM restore_pass WHERE incident_id = :incident),
                            (SELECT coalesce(max(pass), 0) FROM restore_operation WHERE incident_id = :incident)) + 1""").param("incident", incidentId).query(Integer.class).single();
    }

    @Override
    public Set<String> appliedCommands(UUID incidentId) {
        return new HashSet<>(
                jdbc.sql("""
                        SELECT DISTINCT owner || ':' || operation_id || ':' || step FROM restore_step
                        WHERE incident_id = :incident AND outcome IN ('APPLIED', 'ALREADY_APPLIED')""").param("incident", incidentId).query(String.class).list());
    }

    @Override
    public void recordStep(UUID incidentId, long epoch, int pass, RecordedStep step, String outcome) {
        jdbc.sql("""
                        INSERT INTO restore_step (incident_id, epoch, pass, owner, operation_id, step, outcome)
                        VALUES (:incident, :epoch, :pass, :owner, :operation, :step, :outcome)""")
                .param("incident", incidentId)
                .param("epoch", epoch)
                .param("pass", pass)
                .param("owner", step.owner())
                .param("operation", step.operationId())
                .param("step", step.step().name())
                .param("outcome", outcome)
                .update();
    }

    @Override
    public boolean raise(Escalation escalation) {
        EscalationRow row = RestoreRowMapper.toRow(escalation);
        return jdbc.sql("""
                        INSERT INTO recovery_escalation (id, incident_id, epoch, owner, operation_id, step, reason)
                        VALUES (:id, :incident, :epoch, :owner, :operation, :step, :reason)
                        ON CONFLICT DO NOTHING""")
                        .param("id", row.id())
                        .param("incident", row.incidentId())
                        .param("epoch", row.epoch())
                        .param("owner", row.owner())
                        .param("operation", row.operationId())
                        .param("step", row.step())
                        .param("reason", row.reason())
                        .update()
                == 1;
    }

    @Override
    public boolean resolve(UUID incidentId, long epoch, int pass, String escalationId) {
        return jdbc.sql("""
                        INSERT INTO recovery_escalation_resolution (escalation_id, incident_id, epoch, pass)
                        SELECT id, incident_id, :epoch, :pass FROM recovery_escalation
                        WHERE id = :id AND incident_id = :incident
                        ON CONFLICT DO NOTHING""")
                        .param("id", escalationId)
                        .param("incident", incidentId)
                        .param("epoch", epoch)
                        .param("pass", pass)
                        .update()
                == 1;
    }

    @Override
    public List<EscalationResolution> resolutions(UUID incidentId) {
        return jdbc.sql("""
                        SELECT escalation_id, pass FROM recovery_escalation_resolution
                        WHERE incident_id = :incident ORDER BY escalation_id""")
                .param("incident", incidentId)
                .query((row, n) -> new EscalationResolution(row.getString("escalation_id"), row.getInt("pass")))
                .list();
    }

    @Override
    public List<Escalation> escalations(UUID incidentId) {
        return jdbc.sql("""
                        SELECT * FROM recovery_escalation e
                        WHERE incident_id = :incident
                            AND NOT EXISTS (SELECT 1 FROM recovery_escalation_resolution r
                                            WHERE r.escalation_id = e.id)
                        ORDER BY id""")
                .param("incident", incidentId)
                .query((row, n) -> RestoreRowMapper.toDomain(new EscalationRow(
                        row.getString("id"),
                        row.getObject("incident_id", UUID.class),
                        row.getLong("epoch"),
                        row.getString("owner"),
                        row.getObject("operation_id", UUID.class),
                        row.getString("step"),
                        row.getString("reason"))))
                .list();
    }

    @Override
    public void recordPass(
            UUID incidentId,
            long epoch,
            int pass,
            String scope,
            long progressed,
            long retrying,
            long escalations,
            String digest) {
        jdbc.sql("""
                        INSERT INTO restore_pass (incident_id, pass, epoch, scope, progressed, retrying, escalations,
                            escalations_digest)
                        VALUES (:incident, :pass, :epoch, :scope, :progressed, :retrying, :escalations, :digest)""")
                .param("scope", scope)
                .param("retrying", retrying)
                .param("incident", incidentId)
                .param("pass", pass)
                .param("epoch", epoch)
                .param("progressed", progressed)
                .param("escalations", escalations)
                .param("digest", digest)
                .update();
    }

    @Override
    public void recordOperation(
            UUID incidentId,
            long epoch,
            int pass,
            MoneyOperation operation,
            Step after,
            UnfinishedClassification classification,
            String action,
            String evidenceDigest) {
        jdbc.sql("""
                        INSERT INTO restore_operation (incident_id, epoch, pass, operation_id, scope, type,
                            step_before, step_after, class, action, receipts_digest)
                        VALUES (:incident, :epoch, :pass, :operation, :scope, :type, :before, :after, :class,
                            :action, :digest)""")
                .param("incident", incidentId)
                .param("epoch", epoch)
                .param("pass", pass)
                .param("operation", operation.id())
                .param(
                        "scope",
                        operation.scope().tenantId() + "." + operation.scope().bookId())
                .param("type", operation.type().name())
                .param("before", operation.step().name())
                .param("after", after.name())
                .param("class", classification.name())
                .param("action", action)
                .param("digest", evidenceDigest)
                .update();
    }

    @Override
    public int supersedeUnfinished(UUID incidentId, long epoch, int pass, UUID operationId) {
        return jdbc.sql("""
                        INSERT INTO recovery_escalation_resolution (escalation_id, incident_id, epoch, pass)
                        SELECT e.id, e.incident_id, :epoch, :pass FROM recovery_escalation e
                        WHERE e.incident_id = :incident AND e.operation_id = :operation
                            AND e.reason LIKE 'UNFINISHED\\_%'
                            AND NOT EXISTS (SELECT 1 FROM recovery_escalation_resolution r
                                            WHERE r.escalation_id = e.id)""")
                .param("incident", incidentId)
                .param("epoch", epoch)
                .param("pass", pass)
                .param("operation", operationId)
                .update();
    }
}

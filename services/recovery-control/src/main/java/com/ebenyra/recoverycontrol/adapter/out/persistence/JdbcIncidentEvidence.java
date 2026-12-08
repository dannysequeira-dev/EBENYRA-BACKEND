package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.recoverycontrol.application.port.IncidentEvidence;
import com.ebenyra.recoverycontrol.domain.EvidenceEntry;
import com.ebenyra.recoverycontrol.domain.EvidenceItem;
import com.ebenyra.recoverycontrol.domain.EvidenceSet;
import com.ebenyra.recoverycontrol.domain.SubmittedEvidence;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The statement is stored as submitted and read through the same parser. A row whose digest, key or
 * incident disagrees with its statement is refused.
 */
@Repository
public class JdbcIncidentEvidence implements IncidentEvidence {

    private final JdbcClient jdbc;

    public JdbcIncidentEvidence(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public EvidenceSet of(UUID incident) {
        return new EvidenceSet(jdbc.sql("SELECT * FROM incident_evidence WHERE incident_id = :incident")
                .param("incident", incident)
                .query((row, n) -> {
                    SubmittedEvidence evidence = SubmittedEvidence.parseStored(row.getBytes("body"));
                    if (!evidence.digest().equals(row.getString("digest"))
                            || !evidence.incident().equals(incident)
                            || !evidence.item().kind().name().equals(row.getString("kind"))
                            || !evidence.item().key().equals(row.getString("item_key"))) {
                        throw new IllegalStateException("Stored evidence disagrees with its statement");
                    }
                    return new EvidenceEntry(evidence, row.getLong("log_seq"));
                })
                .list());
    }

    @Override
    public void keep(SubmittedEvidence evidence, long logSequence) {
        // The summary columns are what the database checks. They say what the statement says; a CHECK binds the
        // columns, not the body, so the body is parsed again whenever the evidence is read.
        EvidenceItem.Run run = evidence.item() instanceof EvidenceItem.Run kept ? kept : null;
        EvidenceItem.Run.Counters counters = run == null ? null : run.counters();
        jdbc.sql("""
                        INSERT INTO incident_evidence (incident_id, kind, item_key, digest, body, log_seq,
                            statement_version, run_scope, run_status, run_sequence, unexamined, discrepant, orphans,
                            finding_count)
                        VALUES (:incident, :kind, :key, :digest, :body, :sequence,
                            :version, :scope, :status, :runSequence, :unexamined, :discrepant, :orphans, :findings)""")
                .param("incident", evidence.incident())
                .param("kind", evidence.item().kind().name())
                .param("key", evidence.item().key())
                .param("digest", evidence.digest())
                .param("body", evidence.statement().bytes())
                .param("sequence", logSequence)
                .param("version", run == null ? null : 2, java.sql.Types.INTEGER)
                .param("scope", run == null ? null : run.scope(), java.sql.Types.VARCHAR)
                .param("status", run == null ? null : run.status().name(), java.sql.Types.VARCHAR)
                .param("runSequence", run == null ? null : run.runSequence(), java.sql.Types.BIGINT)
                .param("unexamined", counters == null ? null : counters.unexamined(), java.sql.Types.BIGINT)
                .param("discrepant", counters == null ? null : counters.discrepant(), java.sql.Types.BIGINT)
                .param("orphans", counters == null ? null : counters.orphans(), java.sql.Types.BIGINT)
                .param("findings", run == null ? null : (long) run.findings().size(), java.sql.Types.BIGINT)
                .update();
        if (run != null) {
            for (EvidenceItem.Run.Finding finding : run.findings()) {
                jdbc.sql("""
                                INSERT INTO incident_finding (incident_id, finding_id, scope)
                                VALUES (:incident, :finding, :scope)
                                ON CONFLICT (incident_id, finding_id, scope) DO NOTHING""")
                        .param("incident", evidence.incident())
                        .param("finding", finding.id())
                        .param("scope", run.scope())
                        .update();
            }
        }
    }

    @Override
    public Map<String, String> findingScopes(UUID incident, Collection<String> findingIds) {
        Map<String, String> scopes = new HashMap<>();
        if (findingIds.isEmpty()) {
            return scopes;
        }
        jdbc.sql("""
                        SELECT finding_id, scope FROM incident_finding
                        WHERE incident_id = :incident AND finding_id IN (:ids)""")
                .param("incident", incident)
                .param("ids", findingIds)
                .query((row, n) -> scopes.put(row.getString("finding_id"), row.getString("scope")))
                .list();
        return scopes;
    }
}

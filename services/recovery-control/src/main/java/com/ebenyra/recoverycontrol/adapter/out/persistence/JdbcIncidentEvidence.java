package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.recoverycontrol.application.port.IncidentEvidence;
import com.ebenyra.recoverycontrol.domain.EvidenceEntry;
import com.ebenyra.recoverycontrol.domain.EvidenceSet;
import com.ebenyra.recoverycontrol.domain.SubmittedEvidence;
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
                    SubmittedEvidence evidence = SubmittedEvidence.parse(row.getBytes("body"));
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
        jdbc.sql("""
                        INSERT INTO incident_evidence (incident_id, kind, item_key, digest, body, log_seq)
                        VALUES (:incident, :kind, :key, :digest, :body, :sequence)""")
                .param("incident", evidence.incident())
                .param("kind", evidence.item().kind().name())
                .param("key", evidence.item().key())
                .param("digest", evidence.digest())
                .param("body", evidence.statement().bytes())
                .param("sequence", logSequence)
                .update();
    }
}

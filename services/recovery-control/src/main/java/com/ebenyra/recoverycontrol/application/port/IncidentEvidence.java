package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.EvidenceSet;
import com.ebenyra.recoverycontrol.domain.SubmittedEvidence;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/** The append-only evidence of incidents. */
public interface IncidentEvidence {

    EvidenceSet of(UUID incident);

    /**
     * Keeps the evidence. A run also records the identifiers of its findings, each with the scope of the run, in the
     * same transaction.
     */
    void keep(SubmittedEvidence evidence, long logSequence);

    /** The scope in which each of these finding identifiers was first kept in this incident. */
    Map<String, String> findingScopes(UUID incident, Collection<String> findingIds);
}

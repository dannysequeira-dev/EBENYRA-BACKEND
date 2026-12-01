package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.EvidenceSet;
import com.ebenyra.recoverycontrol.domain.SubmittedEvidence;
import java.util.UUID;

/** The append-only evidence of incidents. */
public interface IncidentEvidence {

    EvidenceSet of(UUID incident);

    void keep(SubmittedEvidence evidence, long logSequence);
}

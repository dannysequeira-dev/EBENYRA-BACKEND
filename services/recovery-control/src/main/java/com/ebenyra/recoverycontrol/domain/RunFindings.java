package com.ebenyra.recoverycontrol.domain;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Where the findings of a run are read when only the summary of the run was. The summary of a run names how many
 * findings it has; the findings themselves are kept in a table of their own and read for the one run that a decision
 * needs, so that deciding about one quarantine never reads the findings of every run of the incident.
 */
public interface RunFindings {

    /** Every finding of the run. */
    List<EvidenceItem.Run.Finding> of(EvidenceItem.Run run);

    /** The finding with this identifier in this run, if the run names it. */
    Optional<EvidenceItem.Run.Finding> find(EvidenceItem.Run run, String findingId);

    /** The keys of the runs of the incident that name this finding identifier. */
    Set<String> runsNaming(String findingId);
}

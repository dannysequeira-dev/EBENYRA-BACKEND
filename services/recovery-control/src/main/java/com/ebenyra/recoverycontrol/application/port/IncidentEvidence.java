package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.EvidenceItem;
import com.ebenyra.recoverycontrol.domain.EvidenceSet;
import com.ebenyra.recoverycontrol.domain.SubmittedEvidence;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The append-only evidence of incidents.
 *
 * <p>A statement can be a megabyte and an incident keeps many. Every read that decides something reads the summary
 * that was written with the statement and never the statement; only {@link #statements} reads statements, to show
 * them to an authority.
 */
public interface IncidentEvidence {

    /** The summary of everything kept for the incident, for the decisions that need all of it. */
    EvidenceSet summary(UUID incident);

    /**
     * The summary of only what deciding about one submission needs: the escalation that a review or resolution names,
     * the quarantine that an applied statement names, the runs that name the finding of a quarantine and the newest
     * run of each of their scopes, and the quarantines of the same subject. Nothing else is read, so the cost does not
     * grow with the evidence that is already kept.
     */
    EvidenceSet relevantTo(UUID incident, EvidenceItem item);

    /** The digest of the statement kept under the same kind and key, if there is one. */
    Optional<String> keptDigest(UUID incident, EvidenceItem item);

    /** What the incident already holds that the limits count; {@code scope} is that of a run, or {@code null}. */
    record Usage(long runsInScope, long bytes, long findings) {}

    Usage usage(UUID incident, String scope);

    /**
     * Keeps the evidence. A run also records its findings and the identifiers of its findings, each with the scope of
     * the run, in the same transaction. The database counts the limits again, against {@code recovery_limits}, which
     * the runtime role can read and cannot change.
     *
     * @throws com.ebenyra.common.domain.exceptions.Problem {@code EVIDENCE_LIMIT} (409) when the database refuses a limit
     */
    void keep(SubmittedEvidence evidence, long logSequence);

    /**
     * A quarantine as it was kept, in the incident that kept it first, with the statement that Transactions applied it.
     *
     * @param quarantineDigest SHA-256 of the statement of the quarantine
     * @param applied the statement that it was applied, if there is one
     */
    record KeptQuarantine(
            UUID incident,
            long epoch,
            EvidenceItem.Quarantine quarantine,
            String quarantineDigest,
            Optional<Applied> applied) {}

    /** @param logSequence the control log entry of the statement, which orders it against the runs */
    record Applied(String digest, long logSequence) {}

    /** The quarantine of a finding in whichever incident of this deployment kept it first. */
    Optional<KeptQuarantine> keptQuarantine(String findingId);

    /** The lifts that the incident authorized, from the table of lifts and never from a statement. */
    List<EvidenceSet.Lift> lifts(UUID incident);

    /** The scope in which each of these finding identifiers was first kept in this incident. */
    Map<String, String> findingScopes(UUID incident, Collection<String> findingIds);

    /**
     * Every kept statement, parsed again and checked against its row: the digest, the key and the incident must be
     * those of the statement. Reads all the bytes, so it is for showing the evidence to an authority, never for a
     * decision.
     */
    List<SubmittedEvidence> statements(UUID incident);

    /**
     * Enters that a limit was exceeded and that the refused evidence was not kept. The incident cannot be authorized
     * afterwards: dropping refused evidence must not make it eligible.
     */
    void recordLimitBreach(UUID incident, long logSequence, String limit, String scope, String submissionDigest);
}

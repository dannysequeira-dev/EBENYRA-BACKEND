package com.ebenyra.recoverycontrol.domain;

/**
 * A kept piece of evidence as the decisions of the control plane see it: what it says and the digest of its statement,
 * never the statement itself. A statement can be a megabyte, so reading the evidence of an incident reads only this.
 *
 * @param digest SHA-256 of the statement that was kept
 * @param epoch the epoch that the statement is bound to
 * @param logSequence the control log entry that records it, which orders the entries
 */
public record EvidenceEntry(EvidenceItem item, String digest, RecoveryEpoch epoch, long logSequence) {

    /** The entry of a statement that was parsed in full, as a test or a binding builds it. */
    public static EvidenceEntry of(SubmittedEvidence evidence, long logSequence) {
        return new EvidenceEntry(evidence.item(), evidence.digest(), evidence.epoch(), logSequence);
    }
}

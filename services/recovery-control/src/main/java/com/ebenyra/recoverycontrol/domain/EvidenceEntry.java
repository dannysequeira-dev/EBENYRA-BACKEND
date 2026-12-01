package com.ebenyra.recoverycontrol.domain;

/**
 * A kept piece of evidence.
 *
 * @param logSequence the control log entry that records it, which orders the entries
 */
public record EvidenceEntry(SubmittedEvidence evidence, long logSequence) {}

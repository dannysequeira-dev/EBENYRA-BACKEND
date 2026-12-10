package com.ebenyra.recoverycontrol.domain;

/**
 * The evidence as it stood when it was found complete. Both approvals name exactly this.
 *
 * @param digest of the evidence document
 * @param controlHead the newest control log entry at that moment, as {@code <sequence>:<digest>}
 */
public record EvidenceFreeze(String digest, String controlHead) {}

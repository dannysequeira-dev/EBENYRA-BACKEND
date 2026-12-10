package com.ebenyra.reconciliation.domain;

import java.util.UUID;

/**
 * A sweep that this instance started and holds. Its sequence is the fencing token: every write of the sweep carries it,
 * and the database refuses one whose sweep another instance replaced.
 *
 * @param scopesDigest SHA-256 of the sorted list of scopes that the sweep was told to run
 * @param scopeCount how many scopes that is
 */
public record Sweep(UUID id, long sequence, String owner, String scopesDigest, int scopeCount) {}

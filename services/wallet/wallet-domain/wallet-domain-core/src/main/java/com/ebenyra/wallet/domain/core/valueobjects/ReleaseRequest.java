package com.ebenyra.wallet.domain.core.valueobjects;

import java.util.UUID;

/**
 * A request to lift one freeze. It is bound to the freeze sequence, so that a later freeze, which is
 * new evidence, voids it.
 */
public record ReleaseRequest(UUID id, long freezeSequence, String requestedBy) {}

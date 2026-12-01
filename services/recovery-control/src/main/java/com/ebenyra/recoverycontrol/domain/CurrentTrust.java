package com.ebenyra.recoverycontrol.domain;

import java.util.Optional;

/** What the registry remembers about the current trust document. */
public record CurrentTrust(
        int version, String digest, TrustRoots signers, Optional<TrustRoots> nextRoots, long logSequence) {}

package com.ebenyra.archfixtures.modular.violations.verifierservice.domain.service.handlers;

import com.ebenyra.common.recoverytrust.LiftVerifier;
import com.ebenyra.common.recoverytrust.ReopeningVerifier;
import java.time.Instant;

public final class VerifyingHandler {

    public LiftVerifier.Verified verify(LiftVerifier.Proof proof, ReopeningVerifier.Policy policy, Instant now) {
        return LiftVerifier.verify(proof, policy, "state", now);
    }
}

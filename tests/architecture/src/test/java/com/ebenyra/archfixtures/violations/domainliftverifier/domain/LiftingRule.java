package com.ebenyra.archfixtures.violations.domainliftverifier.domain;

import com.ebenyra.common.recoverytrust.LiftVerifier;
import com.ebenyra.common.recoverytrust.ReopeningVerifier;
import java.time.Instant;

public final class LiftingRule {

    public Object decide(LiftVerifier.Proof proof, ReopeningVerifier.Policy policy, Instant now) {
        return LiftVerifier.verify(proof, policy, "state", now);
    }
}

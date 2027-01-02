package com.ebenyra.playeraccount.config;

import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import java.util.Set;

/** Which credentials may exist. A violation stops the service. */
final class CallerRules {

    private static final Set<String> SCOPED = Set.of("players:eligibility.read");

    private CallerRules() {}

    static void require(ServiceAuthProperties callers) {
        CallerPolicy.requireExplicitScopes(callers, SCOPED);
    }
}

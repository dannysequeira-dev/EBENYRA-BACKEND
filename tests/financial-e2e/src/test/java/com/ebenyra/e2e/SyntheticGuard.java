package com.ebenyra.e2e;

import com.ebenyra.platform.ApiException;
import com.ebenyra.transactions.ProtectionGuard;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;

/**
 * Test-only stand-in for S04 and S05. It exists only in this test module, never in a deployable
 * artifact. Not annotated as configuration, so component scanning cannot pick it up.
 */
class SyntheticGuard {

    static final Set<UUID> EXCLUDED_WALLETS = ConcurrentHashMap.newKeySet();

    @Bean
    @Primary
    ProtectionGuard syntheticProtectionGuard() {
        return (scope, walletId, type, amount) -> {
            if (EXCLUDED_WALLETS.contains(walletId)) {
                throw new ApiException(HttpStatus.FORBIDDEN, "DENIED", "The player is excluded", false);
            }
        };
    }
}

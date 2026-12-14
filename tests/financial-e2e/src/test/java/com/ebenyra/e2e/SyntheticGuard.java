package com.ebenyra.e2e;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.transactions.domain.service.ports.output.ProtectionGuard;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Test-only stand-in for S04 and S05. It exists only in this test module, never in a deployable
 * artifact. Not annotated as configuration, so component scanning cannot pick it up.
 */
class SyntheticGuard {

    static final Set<UUID> EXCLUDED_WALLETS = ConcurrentHashMap.newKeySet();
    /** The guard cannot answer: a retryable failure, which is not a verdict. */
    static final Set<UUID> UNAVAILABLE_WALLETS = ConcurrentHashMap.newKeySet();
    /** Each call flips the answer, so concurrent retries of one key disagree. */
    static final Map<UUID, AtomicInteger> ALTERNATING_WALLETS = new ConcurrentHashMap<>();

    @Bean
    @Primary
    ProtectionGuard syntheticProtectionGuard() {
        return (scope, walletId, type, amount) -> {
            if (UNAVAILABLE_WALLETS.contains(walletId)) {
                return new ProtectionGuard.Verdict.Refused(
                        ErrorKind.UNAVAILABLE, "GUARD_UNAVAILABLE", "No answer", true);
            }
            AtomicInteger calls = ALTERNATING_WALLETS.get(walletId);
            if (EXCLUDED_WALLETS.contains(walletId) || (calls != null && calls.getAndIncrement() % 2 == 1)) {
                return new ProtectionGuard.Verdict.Refused(
                        ErrorKind.FORBIDDEN, "DENIED", "The player is excluded", false);
            }
            return new ProtectionGuard.Verdict.Allowed();
        };
    }
}

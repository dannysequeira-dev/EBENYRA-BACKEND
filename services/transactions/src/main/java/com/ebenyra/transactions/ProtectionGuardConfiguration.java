package com.ebenyra.transactions;

import com.ebenyra.platform.ApiException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;

/**
 * The shipped guard denies. S04 and S05 do not exist yet, so this artifact refuses every new money
 * intent. Replace this bean only with a client of the real protective services; there is
 * deliberately no configuration switch that allows traffic.
 */
@Configuration
public class ProtectionGuardConfiguration {

    @Bean
    ProtectionGuard unavailableProtectionGuard() {
        return (scope, walletId, type, amount) -> {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "GUARD_UNAVAILABLE",
                    "Protection services are unavailable; new money intents are refused",
                    true);
        };
    }
}

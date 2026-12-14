package com.ebenyra.infrastructure.platform;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Workload credentials accepted by a service. Only SHA-256 digests of the tokens are configured.
 *
 * <p>Tokens must be random with at least 256 bits of entropy, which is why an unsalted digest is
 * adequate here. It would not be for human passwords.
 */
@ConfigurationProperties("ebenyra.auth")
public record ServiceAuthProperties(Map<String, Client> callers) {

    public ServiceAuthProperties {
        callers = callers == null ? Map.of() : Map.copyOf(callers);
    }

    /**
     * @param nextTokenSha256 a second accepted digest, so that a credential can be rotated without an
     *     outage: add the next digest, move the client to it, then promote it and remove the old one
     * @param scopes the {@code tenantId/bookId} pairs the credential may act in; none means none
     * @param allScopes only for a core workload that acts on behalf of already authorized records
     * @param expiresAt after this instant the caller is refused; absent means no configured expiry
     */
    public record Client(
            String tokenSha256,
            String nextTokenSha256,
            List<String> permissions,
            List<String> scopes,
            boolean allScopes,
            Instant expiresAt) {

        public Client {
            permissions = permissions == null ? List.of() : List.copyOf(permissions);
            scopes = scopes == null ? List.of() : List.copyOf(scopes);
        }
    }
}

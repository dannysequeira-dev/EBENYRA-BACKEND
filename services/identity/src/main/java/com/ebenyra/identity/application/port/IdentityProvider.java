package com.ebenyra.identity.application.port;

import java.time.Instant;
import java.util.UUID;

/**
 * The OpenID provider, with one client for each tenant. Both calls refuse with PROVIDER_UNAVAILABLE when the tenant has
 * no client or the provider cannot be reached; no remote call is made inside a transaction.
 */
public interface IdentityProvider {

    record Request(String redirectUri, String state, String nonce, String verifier) {}

    /**
     * @param email what the provider states; a hint only, never a means to find a subject
     * @param emailVerified whether the provider states that it verified the address
     * @param authenticatedAt when the person authenticated at the provider; null when it does not say
     */
    record Claims(String issuer, String subject, String email, boolean emailVerified, Instant authenticatedAt) {}

    String authorizationUrl(UUID tenantId, Request request);

    /** Redeems the code and verifies the identity token; refuses with SIGN_IN_REFUSED when it is not acceptable. */
    Claims redeem(UUID tenantId, Request request, String code);
}

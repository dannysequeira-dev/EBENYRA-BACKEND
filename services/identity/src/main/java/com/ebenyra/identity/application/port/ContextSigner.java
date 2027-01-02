package com.ebenyra.identity.application.port;

import com.ebenyra.identity.domain.ScopeKind;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** The only signer of delegated contexts. */
public interface ContextSigner {

    /**
     * @param subject the actor reference outside platform scope
     * @param operation with key and hash, for a MUTATE context only
     */
    record Claims(
            String audience,
            String presenter,
            String principalKind,
            String subject,
            UUID sessionId,
            String accessClass,
            Set<String> permissions,
            ScopeKind scopeKind,
            UUID tenantId,
            UUID bookId,
            UUID accountId,
            String assurance,
            long authTime,
            UUID decisionId,
            long grantVersion,
            long epoch,
            long issuedAt,
            long expiresAt,
            UUID id,
            String operation,
            String operationKey,
            String requestHash) {
        public Claims {
            permissions = Set.copyOf(permissions);
        }
    }

    /** Whether a signing key is configured. */
    boolean available();

    String sign(Claims claims);

    /** Every published key as a public JWK, the signing one among them. */
    List<Map<String, Object>> publicKeys();
}

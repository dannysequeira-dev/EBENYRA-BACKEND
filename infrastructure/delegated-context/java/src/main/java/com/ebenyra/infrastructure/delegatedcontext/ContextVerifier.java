package com.ebenyra.infrastructure.delegatedcontext;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.util.Map;

/**
 * Verification by the owner (contracts/delegated-context.md). Every failure is a {@link ContextRefused}; the filter
 * answers 401 before a use case runs. Exactly ES256 and the own type are accepted.
 */
public final class ContextVerifier {

    /** How far the time of signing may lie ahead of the time of the verifier. */
    private static final long AHEAD_SECONDS = 2;

    private final KeySet keys;
    private final String audience;

    public ContextVerifier(KeySet keys, String audience) {
        this.keys = keys;
        this.audience = audience;
    }

    /**
     * @param presenter the name of the authenticated workload
     * @param expected what the handler computed from the request it received, or null on a reading route
     */
    public DelegatedContext verify(String compact, String presenter, RequestBinding expected) {
        if (compact == null || compact.getBytes(StandardCharsets.UTF_8).length > DelegatedContext.MAX_BYTES) {
            throw new ContextRefused("SIZE");
        }
        KeySet.Trusted trusted;
        Map<String, Object> claims;
        try {
            JWSObject jws = JWSObject.parse(compact);
            JWSHeader header = jws.getHeader();
            if (!JWSAlgorithm.ES256.equals(header.getAlgorithm())) {
                throw new ContextRefused("ALGORITHM");
            }
            if (!new JOSEObjectType(DelegatedContext.TYPE).equals(header.getType())
                    || !DelegatedContext.TYPE.equals(header.getType().getType())) {
                throw new ContextRefused("TYPE");
            }
            if (header.getKeyID() == null || header.getCriticalParams() != null) {
                throw new ContextRefused("HEADER");
            }
            trusted = keys.trusted(header.getKeyID());
            if (!jws.verify(new ECDSAVerifier(trusted.key()))) {
                throw new ContextRefused("SIGNATURE");
            }
            claims = jws.getPayload().toJSONObject();
        } catch (ParseException | JOSEException unreadable) {
            throw new ContextRefused("MALFORMED");
        }
        if (claims == null) {
            throw new ContextRefused("MALFORMED");
        }
        DelegatedContext context = DelegatedContext.read(claims);
        judge(context, presenter, expected, trusted);
        return context;
    }

    private void judge(DelegatedContext context, String presenter, RequestBinding expected, KeySet.Trusted trusted) {
        if (!audience.equals(context.audience())) {
            throw new ContextRefused("AUDIENCE");
        }
        if (!context.presenter().equals(presenter)) {
            throw new ContextRefused("PRESENTER");
        }
        // Before exp without tolerance; signed at most 2 s ahead; no longer than its class allows.
        if (context.issuedAt() > trusted.now().getEpochSecond() + AHEAD_SECONDS
                || trusted.now().getEpochSecond() >= context.expiresAt()
                || context.expiresAt() <= context.issuedAt()
                || context.expiresAt() - context.issuedAt()
                        > context.accessClass().lifetimeSeconds()) {
            throw new ContextRefused("TIME");
        }
        DelegatedContext.AccessClass wanted =
                expected == null ? DelegatedContext.AccessClass.READ : DelegatedContext.AccessClass.MUTATE;
        if (context.accessClass() != wanted) {
            throw new ContextRefused("CLASS");
        }
        if (expected != null && !expected.equals(context.binding())) {
            throw new ContextRefused("BINDING");
        }
        if (context.epoch() != trusted.epoch()) {
            throw new ContextRefused("EPOCH");
        }
    }
}

package com.ebenyra.identity.adapter.out.crypto;

import com.ebenyra.identity.application.port.ContextSigner;
import com.ebenyra.infrastructure.delegatedcontext.ContextScope;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import com.ebenyra.infrastructure.delegatedcontext.RequestBinding;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.ParseException;
import java.util.List;
import java.util.Map;

/**
 * ES256 with keys of a mounted file: a JWK set of private P-256 keys. All of them are published and one signs, so that
 * a key is published before it signs and removed after the longest lifetime. Without a file nothing is signed.
 */
public final class Es256ContextSigner implements ContextSigner {

    private final List<ECKey> keys;
    private final ECKey active;

    public Es256ContextSigner(String keysFile, String activeKeyId) {
        this(keysFile == null || keysFile.isBlank() ? null : read(Path.of(keysFile)), activeKeyId);
    }

    public Es256ContextSigner(JWKSet set, String activeKeyId) {
        if (set == null) {
            this.keys = List.of();
            this.active = null;
            return;
        }
        this.keys = set.getKeys().stream().map(Es256ContextSigner::usable).toList();
        this.active = keys.stream()
                .filter(key -> key.getKeyID().equals(activeKeyId))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("The active signing key is not in the key file"));
    }

    private static ECKey usable(JWK key) {
        if (!(key instanceof ECKey ec)
                || !ec.isPrivate()
                || !Curve.P_256.equals(ec.getCurve())
                || ec.getKeyID() == null) {
            throw new IllegalStateException("Every signing key is a private P-256 key with an identifier");
        }
        return ec;
    }

    private static JWKSet read(Path file) {
        try {
            return JWKSet.parse(Files.readString(file));
        } catch (IOException | ParseException e) {
            // The cause is not chained: a parse error may quote the file.
            throw new IllegalStateException("The signing key file cannot be read");
        }
    }

    @Override
    public boolean available() {
        return active != null;
    }

    @Override
    public String sign(Claims claims) {
        if (active == null) {
            throw new IllegalStateException("No signing key is configured");
        }
        JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.ES256)
                .type(new JOSEObjectType(DelegatedContext.TYPE))
                .keyID(active.getKeyID())
                .build();
        JWSObject object = new JWSObject(header, new Payload(context(claims).claims()));
        try {
            object.sign(new ECDSASigner(active));
        } catch (JOSEException e) {
            throw new IllegalStateException("The context could not be signed", e);
        }
        String compact = object.serialize();
        if (compact.length() > DelegatedContext.MAX_BYTES) {
            throw new IllegalStateException("The context is larger than verifiers accept");
        }
        return compact;
    }

    private static DelegatedContext context(Claims claims) {
        ContextScope scope = switch (claims.scopeKind()) {
            case PLATFORM -> new ContextScope.Platform();
            case TENANT -> new ContextScope.Tenant(claims.tenantId());
            case BOOK -> new ContextScope.Book(claims.tenantId(), claims.bookId(), null);
        };
        return new DelegatedContext(
                claims.audience(),
                claims.presenter(),
                DelegatedContext.PrincipalKind.valueOf(claims.principalKind()),
                claims.subject(),
                claims.sessionId(),
                DelegatedContext.AccessClass.valueOf(claims.accessClass()),
                claims.permissions(),
                scope,
                claims.accountId(),
                claims.assurance(),
                claims.authTime(),
                claims.decisionId(),
                claims.grantVersion(),
                claims.epoch(),
                claims.issuedAt(),
                claims.expiresAt(),
                claims.id(),
                claims.operation() == null
                        ? null
                        : new RequestBinding(claims.operation(), claims.operationKey(), claims.requestHash()));
    }

    @Override
    public List<Map<String, Object>> publicKeys() {
        return keys.stream().map(key -> key.toPublicJWK().toJSONObject()).toList();
    }
}

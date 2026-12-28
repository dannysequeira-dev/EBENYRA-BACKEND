package com.ebenyra.experiencequery.adapter.out.auth;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.Issuers;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;

/** Judged against the configured callers, so that a rotated, expired or narrowed credential ends its sessions. */
public class ConfiguredIssuers implements Issuers {

    private final ServiceAuthProperties callers;

    public ConfiguredIssuers(ServiceAuthProperties callers) {
        this.callers = callers;
    }

    @Override
    public String fingerprint(String credential) {
        return sha256(credential);
    }

    @Override
    public boolean stillAuthorized(
            String caller, String credentialSha256, Scope scope, Instant now, String permission) {
        var client = callers.callers().get(caller);
        return client != null
                && (credentialSha256.equalsIgnoreCase(client.tokenSha256())
                        || credentialSha256.equalsIgnoreCase(client.nextTokenSha256()))
                && (client.expiresAt() == null || now.isBefore(client.expiresAt()))
                && client.permissions().contains(permission)
                && client.scopes().stream().anyMatch((scope.tenantId() + "/" + scope.bookId())::equalsIgnoreCase);
    }

    private static String sha256(String secret) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", impossible);
        }
    }
}

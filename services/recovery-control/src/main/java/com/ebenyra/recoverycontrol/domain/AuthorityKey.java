package com.ebenyra.recoverycontrol.domain;

import java.time.Instant;

/**
 * One version of an authority's public key, as a trust document states it.
 *
 * @param publicKey Base64 of the X.509 SubjectPublicKeyInfo
 * @param keyDigest identifies the key itself, whatever name it is listed under
 */
public record AuthorityKey(
        String principalId,
        String subject,
        AuthorityRole role,
        String keyId,
        int keyVersion,
        String publicKey,
        String keyDigest,
        Instant notBefore,
        Instant notAfter) {

    public AuthorityKey {
        if (!notAfter.isAfter(notBefore)) {
            throw TrustRules.refused("A key must expire after it becomes valid");
        }
    }
}

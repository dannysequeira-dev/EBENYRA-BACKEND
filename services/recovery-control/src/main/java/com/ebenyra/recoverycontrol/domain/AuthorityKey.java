package com.ebenyra.recoverycontrol.domain;

import java.text.Normalizer;
import java.time.Instant;
import java.util.Locale;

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

    /**
     * The subject as it is compared between principals: NFC and lower case. It stops two spellings of
     * one string from standing for two subjects. It cannot show that two strings are two people.
     */
    public String normalisedSubject() {
        return Normalizer.normalize(subject, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    public AuthorityKey {
        if (!notAfter.isAfter(notBefore)) {
            throw TrustRules.refused("A key must expire after it becomes valid");
        }
    }
}

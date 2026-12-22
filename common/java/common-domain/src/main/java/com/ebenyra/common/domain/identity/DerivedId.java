package com.ebenyra.common.domain.identity;

import java.util.UUID;

/**
 * An identifier computed from what it identifies, so that the same inputs give the same identifier on
 * any instance and after any restore. It is a version 8 UUID (RFC 9562) over the canonical encoding of
 * {@link RequestHash}. The purpose separates the identifier spaces and carries their version.
 */
public final class DerivedId {

    private static final String SCHEME = "ebenyra-derived-id/1";

    private DerivedId() {}

    public static UUID of(String purpose, Object... fields) {
        Object[] inputs = new Object[fields.length + 2];
        inputs[0] = SCHEME;
        inputs[1] = purpose;
        System.arraycopy(fields, 0, inputs, 2, fields.length);
        String digest = RequestHash.of(inputs);
        long high = Long.parseUnsignedLong(digest.substring(0, 16), 16);
        long low = Long.parseUnsignedLong(digest.substring(16, 32), 16);
        return new UUID((high & ~0xF000L) | 0x8000L, (low & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L);
    }
}

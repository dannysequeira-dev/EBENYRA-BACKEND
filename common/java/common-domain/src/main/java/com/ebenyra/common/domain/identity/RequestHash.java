package com.ebenyra.common.domain.identity;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

/**
 * Canonical hash of the semantic fields of a command. Callers pass normalized values (for example
 * money as minor units), so that equivalent notations hash equally. Fields are length-prefixed so
 * that no two different field lists can produce the same input.
 */
public final class RequestHash {

    private RequestHash() {}

    public static String of(Object... fields) {
        StringBuilder canonical = new StringBuilder();
        for (Object field : fields) {
            if (field == null) {
                canonical.append("-;");
            } else {
                String value = field.toString();
                canonical.append(value.length()).append(':').append(value).append(';');
            }
        }
        return HexFormat.of().formatHex(Digests.sha256(canonical.toString().getBytes(StandardCharsets.UTF_8)));
    }
}

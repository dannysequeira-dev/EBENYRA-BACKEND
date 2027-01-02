package com.ebenyra.infrastructure.delegatedcontext;

import com.ebenyra.common.domain.identity.Digests;
import java.io.ByteArrayOutputStream;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * What a MUTATE context is bound to (F012-01). Gateway and owner compute it with this class from the request that each
 * of them holds.
 */
public record RequestBinding(String operation, String operationKey, String requestHash) {

    private static final String SCHEME = "ebenyra-request/1";

    private record Pair(byte[] name, byte[] value) {}

    public static RequestBinding of(
            String operation, String operationKey, String method, String rawPath, String rawQuery, byte[] body) {
        return new RequestBinding(operation, operationKey, hash(method, rawPath, rawQuery, body));
    }

    /**
     * @param rawPath the internal path as the owner receives it
     * @param rawQuery the query string as received, or null
     */
    public static String hash(String method, String rawPath, String rawQuery, byte[] body) {
        List<Pair> pairs = pairs(rawQuery);
        ByteArrayOutputStream fields = new ByteArrayOutputStream();
        field(fields, utf8(SCHEME));
        field(fields, utf8(method));
        field(fields, utf8(rawPath));
        field(fields, utf8(Integer.toString(pairs.size())));
        for (Pair pair : pairs) {
            field(fields, pair.name());
            field(fields, pair.value());
        }
        field(fields, body);
        return Digests.sha256Hex(fields.toByteArray());
    }

    /** The key of a route that derives it: SHA-256 of the length-prefixed parts. */
    public static String derivedKey(String... parts) {
        ByteArrayOutputStream fields = new ByteArrayOutputStream();
        for (String part : parts) {
            field(fields, utf8(part));
        }
        return Digests.sha256Hex(fields.toByteArray());
    }

    /** Decoded, then sorted by the UTF-8 bytes of name and value, so that every language orders them alike. */
    private static List<Pair> pairs(String rawQuery) {
        List<Pair> pairs = new ArrayList<>();
        if (rawQuery == null) {
            return pairs;
        }
        for (String part : rawQuery.split("&", -1)) {
            if (part.isEmpty()) {
                continue;
            }
            int equals = part.indexOf('=');
            String name = equals < 0 ? part : part.substring(0, equals);
            String value = equals < 0 ? "" : part.substring(equals + 1);
            pairs.add(new Pair(utf8(decode(name)), utf8(decode(value))));
        }
        Comparator<Pair> byName = (one, other) -> Arrays.compareUnsigned(one.name(), other.name());
        pairs.sort(byName.thenComparing((one, other) -> Arrays.compareUnsigned(one.value(), other.value())));
        return pairs;
    }

    private static String decode(String text) {
        try {
            return URLDecoder.decode(text, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformed) {
            throw new ContextRefused("QUERY_MALFORMED");
        }
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static void field(ByteArrayOutputStream out, byte[] value) {
        out.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(value.length).array());
        out.writeBytes(value);
    }
}

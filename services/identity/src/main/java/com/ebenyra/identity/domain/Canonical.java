package com.ebenyra.identity.domain;

import com.ebenyra.common.domain.identity.Digests;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/**
 * The canonical encoding {@code ebenyra-directory/1} (F012-06), as S01 produces it and every reader verifies it: fields sorted by name, each name and value preceded by
 * its UTF-8 length as a 4-byte big-endian integer. The domain uses no file or buffer API, so UTF-8 is written here.
 */
public final class Canonical {

    public static final String SCHEME = "ebenyra-directory/1";

    private Canonical() {}

    public static byte[] encode(Map<String, String> fields) {
        byte[] all = new byte[0];
        for (Map.Entry<String, String> field : new TreeMap<>(fields).entrySet()) {
            all = concat(all, prefixed(field.getKey()), prefixed(field.getValue()));
        }
        return all;
    }

    /** SHA-256 of the encoding, as lower-case hex. */
    public static String digest(Map<String, String> fields) {
        return Digests.sha256Hex(encode(fields));
    }

    /** The digest at position 0 of an epoch. */
    public static String origin(long epoch) {
        return Digests.sha256Hex(concat(utf8(SCHEME), utf8(Long.toString(epoch))));
    }

    /** {@code SHA-256(previousDigest || canonical(epoch, position, recordType, recordId, record))}. */
    public static String chain(
            String previousDigest,
            long epoch,
            long position,
            String recordType,
            String recordId,
            Map<String, String> record) {
        Map<String, String> entry = new TreeMap<>();
        entry.put("epoch", Long.toString(epoch));
        entry.put("position", Long.toString(position));
        entry.put("recordType", recordType);
        entry.put("recordId", recordId);
        record.forEach((name, value) -> entry.put("record." + name, value));
        return Digests.sha256Hex(concat(HexFormat.of().parseHex(previousDigest), encode(entry)));
    }

    private static byte[] prefixed(String text) {
        byte[] bytes = utf8(text);
        int length = bytes.length;
        byte[] prefix = {(byte) (length >>> 24), (byte) (length >>> 16), (byte) (length >>> 8), (byte) length};
        return concat(prefix, bytes);
    }

    /** As {@code String.getBytes(UTF_8)}, an unpaired surrogate included. */
    static byte[] utf8(String text) {
        byte[] out = new byte[text.length() * 3];
        int size = 0;
        for (int i = 0; i < text.length(); ) {
            int point = text.codePointAt(i);
            i += Character.charCount(point);
            if (point < 0x80) {
                out[size++] = (byte) point;
            } else if (point < 0x800) {
                out[size++] = (byte) (0xC0 | point >>> 6);
                out[size++] = (byte) (0x80 | point & 0x3F);
            } else if (point >= 0xD800 && point <= 0xDFFF) {
                out[size++] = '?';
            } else if (point < 0x10000) {
                out[size++] = (byte) (0xE0 | point >>> 12);
                out[size++] = (byte) (0x80 | point >>> 6 & 0x3F);
                out[size++] = (byte) (0x80 | point & 0x3F);
            } else {
                out[size++] = (byte) (0xF0 | point >>> 18);
                out[size++] = (byte) (0x80 | point >>> 12 & 0x3F);
                out[size++] = (byte) (0x80 | point >>> 6 & 0x3F);
                out[size++] = (byte) (0x80 | point & 0x3F);
            }
        }
        byte[] exact = new byte[size];
        System.arraycopy(out, 0, exact, 0, size);
        return exact;
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) {
            length += part.length;
        }
        byte[] all = new byte[length];
        int at = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, all, at, part.length);
            at += part.length;
        }
        return all;
    }
}

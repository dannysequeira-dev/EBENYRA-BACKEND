package com.ebenyra.identity.domain;

import java.util.Locale;
import java.util.Optional;

/**
 * The network of a source address, read strictly: an IPv4 address by itself, an IPv6 address by its /64, and an
 * IPv4-mapped address as IPv4. Anything else is no address. Nothing is resolved.
 */
public final class SourceAddress {

    private SourceAddress() {}

    public static Optional<String> network(String text) {
        if (text == null || text.length() > 45) {
            return Optional.empty();
        }
        if (text.indexOf(':') < 0) {
            return v4(text).map(value -> "v4:" + dotted(value));
        }
        return v6(text.toLowerCase(Locale.ROOT)).map(SourceAddress::key);
    }

    /** The network cut further, for the audit: an IPv4 /24 or an IPv6 /48. */
    public static String coarse(String text) {
        Optional<String> network = network(text);
        if (network.isEmpty()) {
            return null;
        }
        String value = network.get();
        if (value.startsWith("v4:")) {
            return value.substring(3, value.lastIndexOf('.')) + ".0";
        }
        String[] groups = value.substring(3).split("[:/]");
        return groups[0] + ":" + groups[1] + ":" + groups[2] + "::";
    }

    private static String key(int[] groups) {
        boolean mapped = groups[5] == 0xffff;
        for (int i = 0; i < 5; i++) {
            mapped &= groups[i] == 0;
        }
        if (mapped) {
            return "v4:" + dotted(((long) groups[6] << 16) | groups[7]);
        }
        return "v6:" + Integer.toHexString(groups[0]) + ":" + Integer.toHexString(groups[1]) + ":"
                + Integer.toHexString(groups[2]) + ":" + Integer.toHexString(groups[3]) + "/64";
    }

    private static String dotted(long value) {
        return (value >>> 24) + "." + ((value >>> 16) & 255) + "." + ((value >>> 8) & 255) + "." + (value & 255);
    }

    private static Optional<Long> v4(String text) {
        String[] parts = text.split("\\.", -1);
        if (parts.length != 4) {
            return Optional.empty();
        }
        long value = 0;
        for (String part : parts) {
            if (!part.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(part) > 255) {
                return Optional.empty();
            }
            value = (value << 8) | Integer.parseInt(part);
        }
        return Optional.of(value);
    }

    private static Optional<int[]> v6(String text) {
        String address = text;
        if (address.indexOf('.') >= 0) {
            int last = address.lastIndexOf(':');
            Optional<Long> tail = v4(address.substring(last + 1));
            if (tail.isEmpty()) {
                return Optional.empty();
            }
            address = address.substring(0, last + 1) + Long.toHexString(tail.get() >>> 16) + ":"
                    + Long.toHexString(tail.get() & 0xffff);
        }
        String[] halves = address.split("::", -1);
        if (halves.length > 2) {
            return Optional.empty();
        }
        String[] head = halves[0].isEmpty() ? new String[0] : halves[0].split(":", -1);
        String[] tail = halves.length < 2 || halves[1].isEmpty() ? new String[0] : halves[1].split(":", -1);
        int given = head.length + tail.length;
        if (halves.length == 1 ? given != 8 : given > 7) {
            return Optional.empty();
        }
        int[] groups = new int[8];
        for (int i = 0; i < given; i++) {
            String group = i < head.length ? head[i] : tail[i - head.length];
            if (!group.matches("[0-9a-f]{1,4}")) {
                return Optional.empty();
            }
            groups[i < head.length ? i : 8 - given + i] = Integer.parseInt(group, 16);
        }
        return Optional.of(groups);
    }
}

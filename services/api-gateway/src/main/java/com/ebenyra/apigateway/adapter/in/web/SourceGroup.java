package com.ebenyra.apigateway.adapter.in.web;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.HexFormat;

/** What a source is counted as: an IPv6 address counts as its /64, which one customer holds. */
final class SourceGroup {

    private SourceGroup() {}

    static String of(String source) {
        if (source == null || source.indexOf(':') < 0) {
            return source;
        }
        try {
            if (InetAddress.ofLiteral(source) instanceof Inet6Address address) {
                return HexFormat.of().formatHex(address.getAddress(), 0, 8) + "/64";
            }
        } catch (IllegalArgumentException notALiteral) {
            // Counted as it is.
        }
        return source;
    }
}

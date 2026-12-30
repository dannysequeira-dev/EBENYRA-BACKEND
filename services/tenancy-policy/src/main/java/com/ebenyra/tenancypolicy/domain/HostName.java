package com.ebenyra.tenancypolicy.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** A normalized host that a tenant may bind. The input is already in ASCII form. */
public final class HostName {

    private static final Pattern LABEL = Pattern.compile("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?");

    private static final Set<String> RESERVED = Set.of("localhost", "local", "internal", "invalid", "onion", "arpa");

    /**
     * A small sample of public suffixes of two labels, not the public suffix list: a binding under one of them still
     * needs proof of the DNS record, so the sample only refuses the obvious cases.
     */
    private static final Set<String> PUBLIC_SUFFIXES = Set.of(
            "co.uk", "org.uk", "com.au", "net.au", "co.nz", "com.br", "com.ar", "com.co", "com.mx", "com.pe", "co.za",
            "co.jp", "co.in", "com.cn", "com.tr", "com.uy", "com.py");

    private HostName() {}

    public static String normalize(String ascii, List<String> reservedSuffixes) {
        if (ascii == null) {
            throw refused();
        }
        String host = ascii.toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        String[] labels = host.split("\\.", -1);
        if (host.length() > 253 || labels.length < 2) {
            throw refused();
        }
        for (String label : labels) {
            if (!LABEL.matcher(label).matches()) {
                throw refused();
            }
        }
        // A numeric last label is an address, not a name.
        if (labels[labels.length - 1].matches("[0-9]+|0x[0-9a-f]+")) {
            throw refused();
        }
        if (PUBLIC_SUFFIXES.contains(host) || RESERVED.contains(labels[labels.length - 1])) {
            throw refused();
        }
        for (String reserved : reservedSuffixes) {
            if (host.equals(reserved) || host.endsWith("." + reserved)) {
                throw refused();
            }
        }
        return host;
    }

    private static Problem refused() {
        return Problem.invalid("INVALID_HOST", "The host name cannot be bound");
    }
}

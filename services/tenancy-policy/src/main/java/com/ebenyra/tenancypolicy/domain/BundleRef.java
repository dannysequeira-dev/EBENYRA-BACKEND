package com.ebenyra.tenancypolicy.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.DerivedId;
import java.util.UUID;
import java.util.regex.Pattern;

/** The one bundle of a level: {@code PLATFORM}, {@code JURISDICTION:XX}, {@code TENANT:<id>} and so on. */
public record BundleRef(Level level, String reference) {

    private static final Pattern JURISDICTION = Pattern.compile("[A-Z][A-Z0-9-]{1,15}");

    public BundleRef {
        boolean valid = switch (level) {
            case PLATFORM -> reference == null;
            case JURISDICTION ->
                reference != null && JURISDICTION.matcher(reference).matches();
            case TENANT, OPERATOR, BOOK, BRAND -> reference != null && uuid(reference) != null;
        };
        if (!valid) {
            throw Problem.invalid("INVALID_BUNDLE", "The policy bundle is not well formed");
        }
    }

    public static BundleRef platform() {
        return new BundleRef(Level.PLATFORM, null);
    }

    public static BundleRef of(Level level, UUID id) {
        return new BundleRef(level, id.toString());
    }

    public static BundleRef parse(String key) {
        String[] parts = key == null ? new String[0] : key.split(":", -1);
        if (parts.length < 1 || parts.length > 2) {
            throw Problem.notFound();
        }
        for (Level level : Level.values()) {
            if (level.name().equals(parts[0])) {
                return new BundleRef(level, parts.length == 1 ? null : parts[1]);
            }
        }
        throw Problem.notFound();
    }

    private static UUID uuid(String value) {
        try {
            UUID parsed = UUID.fromString(value);
            return parsed.toString().equals(value) ? parsed : null;
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    public String key() {
        return reference == null ? level.name() : level.name() + ":" + reference;
    }

    /** The identity of the bundle as an aggregate of facts. */
    public UUID id() {
        return DerivedId.of("tenancy-policy-bundle/1", key());
    }

    /** True for a bundle that no tenant owns. */
    public boolean global() {
        return level == Level.PLATFORM || level == Level.JURISDICTION;
    }
}

package com.ebenyra.apigateway.domain;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The scope that a request names: {@code platform}, {@code tenant/<uuid>} or {@code tenant/<uuid>/book/<uuid>}. It is a
 * request and no evidence: S02 decides whether the person may act there.
 */
public record RequestedScope(Kind kind, UUID tenantId, UUID bookId) {

    public enum Kind {
        PLATFORM,
        TENANT,
        BOOK
    }

    private static final String ID = "([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})";
    private static final Pattern FORM = Pattern.compile("tenant/" + ID + "(?:/book/" + ID + ")?");

    public static RequestedScope book(UUID tenantId, UUID bookId) {
        return new RequestedScope(Kind.BOOK, tenantId, bookId);
    }

    public static Optional<RequestedScope> parse(String value) {
        if ("platform".equals(value)) {
            return Optional.of(new RequestedScope(Kind.PLATFORM, null, null));
        }
        var matcher = value == null ? null : FORM.matcher(value);
        if (matcher == null || !matcher.matches()) {
            return Optional.empty();
        }
        UUID tenant = UUID.fromString(matcher.group(1));
        return Optional.of(
                matcher.group(2) == null
                        ? new RequestedScope(Kind.TENANT, tenant, null)
                        : book(tenant, UUID.fromString(matcher.group(2))));
    }

    /** Whether a tenant and a book that a request names are this scope; an absent one is not compared. */
    public boolean covers(UUID tenant, UUID book) {
        return (tenant == null || kind == Kind.PLATFORM || Objects.equals(tenantId, tenant))
                && (book == null || kind != Kind.BOOK || Objects.equals(bookId, book));
    }
}

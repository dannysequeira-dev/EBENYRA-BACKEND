package com.ebenyra.identity.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * What the directory of S01 says about the book of a host. Every missing, unknown or unresolved value denies.
 *
 * @param domainId the binding under which a player session lives
 */
public record BookAccess(
        UUID tenantId, UUID bookId, UUID realmId, UUID domainId, String host, String usableState, Policy policy) {

    private static final Set<String> METHODS = Set.of("local", "google");

    /** Sign-in stays possible while a book is suspended or closing, so that obligations stay reachable. */
    private static final Set<String> OPEN_FOR_SIGN_IN = Set.of("ACTIVE", "SUSPENDED", "CLOSING");

    public record Policy(
            Set<String> methods,
            boolean mfaRequired,
            String minimumAssurance,
            boolean registration,
            boolean publicBrowsing,
            Duration idle,
            Duration absolute) {

        public Policy {
            methods = Set.copyOf(methods);
        }
    }

    /** A requirement above two factors, which needs passkeys, or an unknown one denies. */
    public boolean signInWith(String method) {
        return policy != null
                && OPEN_FOR_SIGN_IN.contains(usableState)
                && policy.methods().contains(method)
                && Assurance.L2.meets(policy.minimumAssurance());
    }

    public boolean secondFactorRequired() {
        return policy == null || policy.mfaRequired() || !Assurance.L1.meets(policy.minimumAssurance());
    }

    public boolean registration(String method) {
        return signInWith(method) && "ACTIVE".equals(usableState) && policy.registration();
    }

    /** The policy of a book record at an instant; null when a value needed for sign-in is missing or unknown. */
    public static Policy policy(Map<String, String> book, Instant now) {
        String prefix = "policy.";
        Instant latest = null;
        try {
            for (int i = 0; book.containsKey("schedule." + i + ".from"); i++) {
                Instant from = Instant.parse(book.get("schedule." + i + ".from"));
                if (!from.isAfter(now) && (latest == null || from.isAfter(latest))) {
                    latest = from;
                    prefix = "schedule." + i + ".";
                }
            }
            String methods = book.get(prefix + "value.auth.sign-in-methods");
            String mfa = book.get(prefix + "value.auth.player-mfa-required");
            String assurance = book.get(prefix + "value.auth.minimum-assurance");
            String idle = book.get(prefix + "value.session.max-idle-minutes");
            String absolute = book.get(prefix + "value.session.max-absolute-minutes");
            if (methods == null || mfa == null || assurance == null || idle == null || absolute == null) {
                return null;
            }
            Set<String> allowed = Set.of(methods.split(","));
            if (!METHODS.containsAll(allowed)) {
                return null;
            }
            return new Policy(
                    allowed,
                    !"false".equals(mfa),
                    assurance,
                    "true".equals(book.get(prefix + "value.access.player-registration")),
                    "true".equals(book.get(prefix + "value.access.public-browsing")),
                    Duration.ofMinutes(Long.parseLong(idle)),
                    Duration.ofMinutes(Long.parseLong(absolute)));
        } catch (DateTimeParseException | IllegalArgumentException malformed) {
            return null;
        }
    }
}

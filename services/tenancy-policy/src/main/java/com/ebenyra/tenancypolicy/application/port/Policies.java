package com.ebenyra.tenancypolicy.application.port;

import com.ebenyra.tenancypolicy.domain.BundleRef;
import com.ebenyra.tenancypolicy.domain.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Policy bundles, their immutable versions and their publication history. */
public interface Policies {

    /** The owner of a bundle: all null for the platform and a jurisdiction. */
    record Owner(UUID tenantId, UUID operatorId, UUID bookId, UUID brandId) {}

    record Version(String state, String digest, String author, Map<String, String> values) {
        public Version {
            values = Map.copyOf(values);
        }
    }

    /** Inserts the bundle if it is missing and locks its row. */
    void lockBundle(BundleRef bundle, Owner owner, boolean exclusive);

    /** The owner of an existing bundle. */
    Optional<Owner> owner(String bundleKey);

    int nextNumber(String bundleKey);

    void add(
            String bundleKey,
            UUID tenantId,
            int number,
            Map<String, String> values,
            String digest,
            String author,
            String reason);

    Optional<Version> version(String bundleKey, int number);

    void submit(String bundleKey, int number);

    /** A statement of a publication and the instant from which that publication is live. */
    record Timed(Instant from, Statement statement) {}

    /**
     * In one read: for each bundle, the statements of the publication in force at {@code now} and of every later one.
     */
    List<Timed> timeline(List<String> bundleKeys, Instant now);

    /** The statements of the live publications of these bundles at an instant. */
    List<Statement> statements(List<String> bundleKeys, Instant at);

    boolean liveAt(String bundleKey, Instant effectiveFrom);

    /** The latest live start of a version that is not before the instant. */
    Optional<Instant> liveStart(String bundleKey, int number, Instant notBefore);

    /** Appends the publication and its live position. Returns the sequence of the event in the bundle. */
    int publish(
            String bundleKey,
            UUID tenantId,
            int number,
            Instant effectiveFrom,
            String requester,
            String approver,
            String reason);

    int withdraw(String bundleKey, UUID tenantId, int number, Instant effectiveFrom, String requester, String reason);
}

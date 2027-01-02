package com.ebenyra.identity.application.port;

import java.time.Instant;
import java.util.UUID;

/** Reservations of attempts, committed before the work that they limit. */
public interface Attempts {

    record Failures(int count, Instant last) {}

    /** @param device null unless the attempt comes from a known browser */
    record Reservation(
            UUID id,
            String kind,
            String realmKey,
            String nameKey,
            String sourceKey,
            String netKey,
            String device,
            Instant at) {

        /** For a kind that no limit counts by the larger network. */
        public Reservation(
                UUID id, String kind, String realmKey, String nameKey, String sourceKey, String device, Instant at) {
            this(id, kind, realmKey, nameKey, sourceKey, sourceKey, device, at);
        }
    }

    /** Serializes the reservations of one name. */
    void lock(String nameKey);

    Failures ofPair(String nameKey, String sourceKey, Instant since);

    Failures ofName(String nameKey, Instant since);

    Failures ofDevice(String device, Instant since);

    /** Password and second-factor attempts of one source, over all names, that did not succeed. */
    int failuresOfSource(String sourceKey, Instant since);

    /** The same over the larger network of sources. */
    int failuresOfNet(String netKey, Instant since);

    int requestsOfNet(String kind, String netKey, Instant since);

    /** Unsuccessful attempts of one kind and name. */
    int failures(String kind, String nameKey, Instant since);

    /** The same over a realm and its audience. */
    int failuresOfRealm(String realmKey, Instant since);

    /** Requests of one kind that were reserved. */
    int requestsOfName(String kind, String nameKey, Instant since);

    int requestsOfSource(String kind, String sourceKey, Instant since);

    int requestsOfRealm(String kind, String realmKey, Instant since);

    void reserve(Reservation reservation);

    void resolve(UUID id, String outcome);

    void countRefusal(String reason, Instant now);

    /** Failed second factors that count against this key. */
    int factorFailures(String key, Instant since);

    int factorFailuresOfDevice(String device, Instant since);

    /** A password changed with a second factor clears what was counted. */
    void forgiveFactorFailures(String key);

    /** Refusals of one reason that were counted since then. */
    long refusals(String reason, Instant since);

    int purge(Instant before);
}

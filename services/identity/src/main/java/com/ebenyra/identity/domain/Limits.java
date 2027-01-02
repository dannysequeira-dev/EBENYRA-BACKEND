package com.ebenyra.identity.domain;

/**
 * The committed limits over all names, in the window of the throttle.
 *
 * @param sourceFailures unsuccessful guesses of one source network
 * @param aggregateFailures the same of the larger network of it: an IPv4 /24 or an IPv6 /48
 * @param realmFailures beyond these in one realm and audience, sources that have failed themselves are refused and
 *     the others are slowed; a known browser is not held by it
 * @param realmRequests mail or federated requests of one kind in one realm and audience
 */
public record Limits(int sourceFailures, int aggregateFailures, int realmFailures, int realmRequests) {
    public Limits {
        if (sourceFailures < 1 || aggregateFailures < 1 || realmFailures < 1 || realmRequests < 1) {
            throw new IllegalArgumentException("Limits must be positive");
        }
    }
}
